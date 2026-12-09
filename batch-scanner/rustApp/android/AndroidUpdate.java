package com.piliang.batch.rusthost;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.JsonReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

@SuppressWarnings("deprecation")
public final class AndroidUpdate {
    private static final String PACKAGE = "com.piliang.batch";
    private static final String ABI = "arm64-v8a";
    private static final String ABI_METADATA = "com.piliang.batch.update.ABI";
    private static final String CERT = "7b946b6579869e69bbfb814748c7a400acfae8a0f480f44d8ad5de81e8085d6c";
    private static final String REPO = "zhf521/wanchun-assistant-update-pilot";
    private static final URI MANIFEST = URI.create("https://gitee.com/api/v5/repos/" + REPO
            + "/contents/latest/version.json?ref=master");
    private static final String RELEASE_ROOT = "https://gitee.com/" + REPO + "/releases/download/v";
    private static final String APK_NAME = "wanchun-assistant-rust-arm64-v8a.apk";
    private static final int MAX_MANIFEST = 64 * 1024;
    private static final int MAX_ENVELOPE = 128 * 1024;
    private static final long MAX_APK = 256L * 1024 * 1024;
    private static final int MAX_REQUESTS = 3;
    private static final int IO_TIMEOUT_MS = 8000;
    private static final String CACHE_NAME = "stable-update.apk";
    private static final Object DOWNLOAD_LOCK = new Object();
    private static final int SIGNING_FLAGS = Build.VERSION.SDK_INT >= 28
            ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;

    private static Release available;
    // -1 表示当前不可取消，0 至 100 为可取消阶段的下载百分比。
    private static volatile int progress = -1;
    private static volatile boolean cancelled;

    private AndroidUpdate() {}

    public static int downloadProgress(boolean cancel) {
        if (cancel) {
            synchronized (DOWNLOAD_LOCK) {
                if (progress >= 0) cancelled = true;
            }
        }
        return progress;
    }

    public static synchronized String update(Context context, boolean install) throws Exception {
        return update(context, install, false);
    }

    public static synchronized String update(Context context, boolean install, boolean mygo) throws Exception {
        if (!PACKAGE.equals(context.getPackageName()) || Build.VERSION.SDK_INT < 26) {
            return status("unsupported").toString();
        }
        if (!install) available = null;
        PackageManager pm = context.getPackageManager();
        PackageInfo installed = pm.getPackageInfo(PACKAGE, PackageManager.GET_META_DATA | SIGNING_FLAGS);
        if (installed.applicationInfo == null || !Arrays.asList(Build.SUPPORTED_ABIS).contains(ABI)
                || !isArm64(installed, mygo)) {
            return status("unsupported").toString();
        }

        File file = new File(context.getCacheDir(), CACHE_NAME);
        if (file.exists() && !file.delete()) throw new IOException("无法清理上次下载");
        try {
            if (!install) {
                Map<String, Object> manifest = readManifest();
                Object schema = manifest.get("schemaVersion");
                if ("no-release".equals(manifest.get("status"))
                        && (Long.valueOf(1).equals(schema)
                        || (schema == null && Boolean.TRUE.equals(manifest.get("pilot"))))) {
                    return status("no_release").toString();
                }
                Release release = new Release(manifest);
                if (release.code <= versionCode(installed)) return status("current").toString();
                available = release;
                return status("available").put("version", release.version)
                        .put("notes", release.notes).toString();
            }

            Release release = available;
            if (release == null || release.code <= versionCode(installed)) {
                throw new IOException("请重新检查更新");
            }
            requireTrustedSigner(installed);
            if (!pm.canRequestPackageInstalls()) {
                try {
                    context.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + PACKAGE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (RuntimeException error) {
                    throw new IOException("无法打开安卓安装来源设置");
                }
                return message("允许此来源安装后，返回应用再点「下载并安装」");
            }

            synchronized (DOWNLOAD_LOCK) {
                cancelled = false;
                progress = 0;
            }
            try {
                download(release, file);
                verifyArchive(pm, release, file, versionCode(installed));
                return message(install(context, file, mygo));
            } catch (IOException error) {
                if (cancelled) return message("已取消下载");
                throw error;
            } finally {
                synchronized (DOWNLOAD_LOCK) {
                    progress = -1;
                    cancelled = false;
                }
            }
        } catch (RateLimited error) {
            return status("rate_limited").toString();
        } finally {
            if (file.exists() && !file.delete()) throw new IOException("无法清理下载缓存");
        }
    }

    private static boolean isArm64(PackageInfo installed, boolean mygo) throws IOException {
        if (mygo) {
            try (ZipFile apk = new ZipFile(installed.applicationInfo.sourceDir)) {
                return apk.getEntry("lib/" + ABI + "/libmygoapp.so") != null;
            }
        }
        return installed.applicationInfo.metaData != null
                && ABI.equals(installed.applicationInfo.metaData.getString(ABI_METADATA));
    }

    private static JSONObject status(String value) throws Exception {
        return new JSONObject().put("status", value);
    }

    private static String message(String value) throws Exception {
        return status("finished").put("message", value).toString();
    }

    private static class RateLimited extends IOException {}

    private static HttpsURLConnection connect(URI uri, String accept, long deadline) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        int timeout = (int) Math.min(IO_TIMEOUT_MS, deadline - SystemClock.elapsedRealtime());
        if (timeout <= 0) throw new IOException("网络操作超时");
        connection.setConnectTimeout(timeout);
        connection.setReadTimeout(timeout);
        connection.setRequestProperty("Accept", accept);
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setRequestProperty("Cache-Control", "no-cache");
        return connection;
    }

    private static int response(HttpsURLConnection connection) throws IOException {
        int code = connection.getResponseCode();
        if (code == 429 || (code == 403 && "0".equals(connection.getHeaderField("X-RateLimit-Remaining")))) {
            throw new RateLimited();
        }
        return code;
    }

    private static void requireOk(int code) throws IOException {
        if (code != 200) throw new DownloadProblem("Gitee 返回状态码 " + code);
    }

    private static Map<String, Object> readManifest() throws IOException {
        long deadline = SystemClock.elapsedRealtime() + 16_000;
        byte[] data;
        try {
            HttpsURLConnection connection = connect(MANIFEST, "application/json", deadline);
            try {
                requireOk(response(connection));
                if (connection.getContentLengthLong() > MAX_ENVELOPE) {
                    throw new DownloadProblem("Gitee 清单外层超过大小限制");
                }
                try (InputStream input = connection.getInputStream();
                     ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[4096];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        checkDeadline(deadline);
                        if (output.size() + count > MAX_ENVELOPE) {
                            throw new DownloadProblem("Gitee 清单外层超过大小限制");
                        }
                        output.write(buffer, 0, count);
                    }
                    checkDeadline(deadline);
                    data = output.toByteArray();
                }
            } finally {
                connection.disconnect();
            }
        } catch (RateLimited | DownloadProblem error) {
            throw error;
        } catch (java.net.SocketTimeoutException error) {
            throw new IOException("读取 Gitee 清单超时");
        } catch (IOException error) {
            throw new IOException("无法读取 Gitee 清单，请检查网络");
        }

        try {
            Map<String, Object> envelope = parseObject(data);
            if (!"base64".equals(envelope.get("encoding"))) throw new IOException();
            Object raw = envelope.get("content");
            if (!(raw instanceof String)) throw new IOException();
            String encoded = ((String) raw).replaceAll("[\\r\\n\\t ]", "");
            if (encoded.length() > ((MAX_MANIFEST + 2) / 3) * 4) throw new IOException();
            byte[] decoded = Base64.getDecoder().decode(encoded);
            if (decoded.length > MAX_MANIFEST) throw new IOException();
            return parseObject(decoded);
        } catch (IOException | IllegalArgumentException | IllegalStateException error) {
            throw new IOException("Gitee 清单编码、大小或格式无效");
        }
    }

    private static Map<String, Object> parseObject(byte[] bytes) throws IOException {
        String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        Map<String, Object> fields = new HashMap<>();
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if (fields.containsKey(name)) throw new IOException();
                Object value = null;
                switch (reader.peek()) {
                    case STRING:
                        value = reader.nextString();
                        break;
                    case BOOLEAN:
                        value = reader.nextBoolean();
                        break;
                    case NUMBER:
                        String number = reader.nextString();
                        if (number.matches("-?(?:0|[1-9][0-9]*)")) {
                            try {
                                value = Long.valueOf(number);
                            } catch (NumberFormatException ignored) {
                                // 超出 64 位范围的数值不满足整数字段约束。
                            }
                        }
                        break;
                    default:
                        reader.skipValue();
                }
                // 保留键，即使字段类型无效也要拒绝重复键。
                fields.put(name, value == null ? JSONObject.NULL : value);
            }
            reader.endObject();
            if (reader.peek() != android.util.JsonToken.END_DOCUMENT) throw new IOException();
        }
        return fields;
    }

    private static final class Release {
        final long code, size;
        final String version, notes, sha;
        final URI url;

        Release(Map<String, Object> fields) throws IOException {
            if (!Long.valueOf(1).equals(fields.get("schemaVersion"))
                    || !"available".equals(fields.get("status"))
                    || !PACKAGE.equals(fields.get("packageName"))
                    || !"stable".equals(fields.get("channel"))
                    || !ABI.equals(fields.get("abi"))) {
                throw new IOException("更新清单的格式版本、状态、包名、通道或架构无效");
            }
            code = positiveInteger(fields, "versionCode");
            size = positiveInteger(fields, "sizeBytes");
            if (size > MAX_APK) throw new IOException("安装包超过下载上限");
            version = stringField(fields, "version");
            notes = stringField(fields, "notes");
            sha = stringField(fields, "sha256");
            if (!version.matches("[A-Za-z0-9][A-Za-z0-9._+\\-]{0,79}")) {
                throw new IOException("更新版本名无效");
            }
            if (!sha.matches("[0-9a-f]{64}")) throw new IOException("更新摘要格式无效");
            String expected = RELEASE_ROOT + version + "/" + APK_NAME;
            if (!expected.equals(stringField(fields, "apkUrl"))) {
                throw new IOException("安装包首跳地址与正式发行附件不匹配");
            }
            url = URI.create(expected);
        }

        private static long positiveInteger(Map<String, Object> fields, String name) throws IOException {
            Object value = fields.get(name);
            if (!(value instanceof Long) || (Long) value <= 0) {
                throw new IOException("更新清单整数字段无效：" + name);
            }
            return (Long) value;
        }

        private static String stringField(Map<String, Object> fields, String name) throws IOException {
            Object value = fields.get(name);
            if (!(value instanceof String)) throw new IOException("更新清单文本字段无效：" + name);
            return (String) value;
        }
    }

    private static URI redirect(URI current, String location) throws IOException {
        if (location == null || location.isEmpty() || location.length() > 8192) {
            throw new DownloadProblem("安装包跳转地址无效");
        }
        URI next;
        try {
            next = current.resolve(new URI(location));
        } catch (java.net.URISyntaxException | IllegalArgumentException error) {
            throw new DownloadProblem("安装包跳转地址无效");
        }
        String host = next.getHost();
        if (!"https".equals(next.getScheme()) || (!"gitee.com".equals(host) && !"foruda.gitee.com".equals(host))
                || next.getRawUserInfo() != null || next.getRawFragment() != null
                || !(host.equals(next.getRawAuthority()) || (host + ":443").equals(next.getRawAuthority()))) {
            throw new DownloadProblem("安装包跳转超出许可范围");
        }
        return next;
    }

    private static void download(Release release, File file) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 300_000;
        URI url = release.url;
        for (int request = 1; request <= MAX_REQUESTS; request++) {
            checkDownload(deadline);
            HttpsURLConnection connection;
            try {
                connection = connect(url, "*/*", deadline);
            } catch (IOException | RuntimeException error) {
                throw new IOException("无法连接 Gitee 下载服务");
            }
            try {
                int code = response(connection);
                checkDownload(deadline);
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    if (request == MAX_REQUESTS) break;
                    url = redirect(url, connection.getHeaderField("Location"));
                    continue;
                }
                requireOk(code);
                long declared = connection.getContentLengthLong();
                if (declared >= 0 && declared != release.size) {
                    throw new DownloadProblem("安装包长度不一致");
                }
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                try (InputStream input = connection.getInputStream();
                     OutputStream output = new FileOutputStream(file)) {
                    byte[] buffer = new byte[64 * 1024];
                    long total = 0;
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        checkDownload(deadline);
                        total += count;
                        if (total > release.size) throw new DownloadProblem("安装包长度超过清单值");
                        output.write(buffer, 0, count);
                        digest.update(buffer, 0, count);
                        progress = (int) (total * 100 / release.size);
                    }
                    checkDownload(deadline);
                    if (total != release.size) throw new DownloadProblem("安装包长度不一致");
                }
                if (!release.sha.equals(hex(digest.digest()))) throw new DownloadProblem("安装包摘要不一致");
                return;
            } catch (RateLimited | DownloadProblem error) {
                throw error;
            } catch (java.net.SocketTimeoutException error) {
                throw new IOException("下载安装包超时");
            } catch (IOException | RuntimeException error) {
                // HTTP 实现的异常可能包含临时 URL。
                throw new IOException("下载安装包失败，请检查网络或缓存空间");
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("安装包跳转次数超过限制");
    }

    private static class DownloadProblem extends IOException {
        DownloadProblem(String message) {
            super(message);
        }
    }

    private static void checkDeadline(long deadline) throws IOException {
        if (SystemClock.elapsedRealtime() >= deadline) throw new DownloadProblem("网络操作超时");
    }

    private static void checkDownload(long deadline) throws IOException {
        if (cancelled) throw new DownloadProblem("已取消下载");
        checkDeadline(deadline);
    }

    private static long versionCode(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) result.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return result.toString();
    }

    private static void requireTrustedSigner(PackageInfo info) throws Exception {
        Signature[] signers = Build.VERSION.SDK_INT >= 28
                ? (info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners())
                : info.signatures;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        if (signers == null || signers.length != 1
                || !CERT.equals(hex(digest.digest(signers[0].toByteArray())))) {
            throw new IOException("安装包或当前应用的签名证书不受信任");
        }
    }

    private static void verifyArchive(PackageManager pm, Release release, File file, long installedCode)
            throws Exception {
        PackageInfo archive = pm.getPackageArchiveInfo(file.getPath(), SIGNING_FLAGS);
        if (archive == null || !PACKAGE.equals(archive.packageName)
                || !release.version.equals(archive.versionName)
                || versionCode(archive) != release.code || versionCode(archive) <= installedCode) {
            throw new IOException("安装包的包名、版本或构建号不匹配");
        }
        requireTrustedSigner(archive);
        boolean hasNativeLibrary = false;
        try (ZipFile zip = new ZipFile(file)) {
            java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                if (cancelled) throw new IOException("已取消下载");
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || !name.startsWith("lib/")) continue;
                if (!name.matches("lib/arm64-v8a/[^/]+\\.so")) {
                    throw new IOException("安装包包含非正式 arm64-v8a 原生库");
                }
                byte[] header = new byte[20];
                try (java.io.DataInputStream input = new java.io.DataInputStream(zip.getInputStream(entry))) {
                    input.readFully(header);
                }
                // ELF 头必须声明 64 位、小端和 AArch64。
                if (header[0] != 0x7f || header[1] != 'E' || header[2] != 'L' || header[3] != 'F'
                        || header[4] != 2 || header[5] != 1
                        || (header[18] & 0xff) != 183 || header[19] != 0) {
                    throw new IOException("安装包的原生库架构无效");
                }
                hasNativeLibrary = true;
            }
        }
        if (!hasNativeLibrary) throw new IOException("安装包缺少 arm64-v8a 原生库");
    }

    private static String install(Context context, File file, boolean mygo) throws Exception {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(PACKAGE);
        params.setSize(file.length());
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        }
        int sessionId = installer.createSession(params);
        String action = PACKAGE + ".UPDATE_INSTALL." + UUID.randomUUID();
        CompletableFuture<String> result = new CompletableFuture<>();
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context receiverContext, Intent intent) {
                int code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirmation = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                    try {
                        if (confirmation == null) throw new IllegalStateException();
                        context.startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (RuntimeException error) {
                        result.completeExceptionally(new IOException("无法打开安卓安装确认"));
                    }
                } else if (code == PackageInstaller.STATUS_SUCCESS) {
                    result.complete("更新已安装");
                } else if (code == PackageInstaller.STATUS_FAILURE_ABORTED) {
                    result.complete("已取消安装");
                } else {
                    result.complete("安卓安装失败，状态码 " + code);
                }
            }
        };

        boolean registered = false, finished = false;
        PendingIntent pending = null;
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            try (InputStream input = new FileInputStream(file);
                 OutputStream output = session.openWrite("base.apk", 0, file.length())) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (cancelled) throw new IOException("已取消下载");
                    output.write(buffer, 0, count);
                }
                session.fsync(output);
            }
            if (!file.delete()) throw new IOException("无法清理下载缓存");
            IntentFilter filter = new IntentFilter(action);
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                String permission = mygo ? ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" : ".UPDATE_RESULT";
                context.registerReceiver(receiver, filter, PACKAGE + permission, null);
            }
            registered = true;
            Intent callback = new Intent(action).setPackage(PACKAGE);
            pending = PendingIntent.getBroadcast(context, sessionId, callback,
                    Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            synchronized (DOWNLOAD_LOCK) {
                if (cancelled) throw new IOException("已取消下载");
                progress = -1;
            }
            session.commit(pending.getIntentSender());
            String message = result.get(5, TimeUnit.MINUTES);
            finished = true;
            return message;
        } catch (TimeoutException error) {
            throw new IOException("等待安卓确认超时");
        } catch (java.util.concurrent.ExecutionException error) {
            throw new IOException("无法打开安卓安装确认");
        } finally {
            if (pending != null) pending.cancel();
            if (registered) context.unregisterReceiver(receiver);
            if (!finished) installer.abandonSession(sessionId);
        }
    }
}
