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
import android.util.JsonToken;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

@SuppressWarnings("deprecation")
public final class AndroidUpdate {
    private static final String TAG = "WanchunUpdate";
    private static final String PACKAGE = "com.piliang.batch";
    private static final String ABI = "arm64-v8a";
    private static final String ABI_METADATA = "com.piliang.batch.update.ABI";
    private static final String CERT = "7b946b6579869e69bbfb814748c7a400acfae8a0f480f44d8ad5de81e8085d6c";
    private static final String REPO = "wanchun-tech/wanchun-assistant";
    private static final URI API_LATEST = URI.create("https://api.github.com/repos/" + REPO + "/releases/latest");
    private static final URI RELEASE_LATEST = URI.create("https://github.com/" + REPO + "/releases/latest");
    private static final String RELEASE_ROOT = "https://github.com/" + REPO + "/releases/";
    private static final String APK_NAME_MYGO = "wanchun-assistant-mygo-arm64-v8a.apk";
    private static final String APK_NAME_RUST = "wanchun-assistant-rust-arm64-v8a.apk";
    private static final String TAG_PATTERN = "v[A-Za-z0-9][A-Za-z0-9._+\\-]{0,79}";

    // 下载源列表。第一项是 GitHub 直连，其余是公益加速源，格式统一为「前缀 + 完整 GitHub 发行附件地址」。
    // 添加：把实测能返回正确字节的前缀（必须以 https:// 开头并以 / 结尾）追加到数组末尾，然后重新打包。
    // 移除：删掉对应一行即可；数组长度变化不需要改其他代码。
    // 探测方法见 batch-scanner/mygoPreview/tools/probe-update-sources.ps1。
    // 加速源只能转发字节，安装包仍按 GitHub 给出的摘要、签名和架构校验，所以源不可信也不会装错包。
    private static final String[] DOWNLOAD_SOURCES = {
        "",
        "https://gh-proxy.com/",
        "https://hub.ddayh.com/",
        "https://gh.idayer.com/",
        "https://ghproxy.icu/",
        "https://gh-proxy.org/",
        "https://ghfast.top/",
        "https://ghproxy.net/",
    };

    private static final int MAX_MANIFEST = 64 * 1024;
    private static final int MAX_API = 256 * 1024;
    private static final long MAX_APK = 256L * 1024 * 1024;
    private static final int MAX_REDIRECTS = 3;
    private static final int IO_TIMEOUT_MS = 8000;
    // 备用通道的总时限：发行页逐个源尝试、清单附件按测速顺序逐个源尝试，各自共用一个时限，
    // 避免直连超时把后面的加速源时间挤掉。
    private static final int RELEASE_PAGE_BUDGET_MS = 12_000;
    private static final int MANIFEST_BUDGET_MS = 12_000;
    private static final int PROBE_BYTES = 256 * 1024;
    private static final long PROBE_DEADLINE_MS = 5000;
    private static final String CACHE_NAME = "stable-update.apk";
    private static final Object DOWNLOAD_LOCK = new Object();
    private static final int SIGNING_FLAGS = Build.VERSION.SDK_INT >= 28
            ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;

    private static Release available;
    // -1 表示当前不可取消，0 至 100 为可取消阶段的下载百分比。
    private static volatile int progress = -1;
    private static volatile boolean cancelled;
    // 当前使用的下载源主机名，供界面显示和日志排查。
    private static volatile String source = "";

    private AndroidUpdate() {}

    public static int downloadProgress(boolean cancel) {
        if (cancel) {
            synchronized (DOWNLOAD_LOCK) {
                if (progress >= 0) cancelled = true;
            }
        }
        return progress;
    }

    public static String downloadSource() {
        return source;
    }

    public static synchronized String update(Context context, boolean install) throws Exception {
        return update(context, install, false);
    }

    public static synchronized String update(Context context, boolean install, boolean mygo) throws Exception {
        // 旧的 Rust 版不再支持应用内更新：发行里没有它的附件，直接返回不支持，不去请求 GitHub。
        if (!mygo) return status("unsupported").toString();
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
                Release release = readManifest(mygo);
                if (release == null) return status("no_release").toString();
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
                verifyArchive(pm, release, file, versionCode(installed), mygo);
                return message(install(context, file, mygo));
            } catch (IOException error) {
                if (cancelled) return message("已取消下载");
                throw error;
            } finally {
                synchronized (DOWNLOAD_LOCK) {
                    progress = -1;
                    cancelled = false;
                }
                source = "";
            }
        } catch (RateLimited error) {
            return status("rate_limited").put("message", error.getMessage()).toString();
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

    // 提示文字固定由本类生成，底层异常消息可能带临时地址，一律不外传。
    private static class Safe extends IOException {
        Safe(String message) {
            super(message);
        }
    }

    private static class RateLimited extends Safe {
        RateLimited(String message) {
            super(message);
        }
    }

    private static class NoRelease extends Safe {
        NoRelease() {
            super("暂无正式发行");
        }
    }

    private static class DownloadProblem extends Safe {
        DownloadProblem(String message) {
            super(message);
        }
    }

    private static HttpsURLConnection connect(URI uri, String accept, long deadline) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        int timeout = (int) Math.min(IO_TIMEOUT_MS, deadline - SystemClock.elapsedRealtime());
        if (timeout <= 0) throw new Safe("网络操作超时");
        connection.setConnectTimeout(timeout);
        connection.setReadTimeout(timeout);
        connection.setRequestProperty("Accept", accept);
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setRequestProperty("Cache-Control", "no-cache");
        connection.setRequestProperty("User-Agent", "wanchun-assistant-update");
        return connection;
    }

    // 跟随跳转并返回最终响应，跳数上限 MAX_REDIRECTS，每一跳都要通过 https 与地址检查。
    private static HttpsURLConnection open(URI url, String accept, long deadline, String range)
            throws IOException {
        for (int hop = 0; ; hop++) {
            requirePublicHost(url);
            HttpsURLConnection connection;
            try {
                connection = connect(url, accept, deadline);
            } catch (Safe error) {
                throw error;
            } catch (IOException | RuntimeException error) {
                throw new Safe("无法连接下载服务");
            }
            if (range != null) connection.setRequestProperty("Range", range);
            int code;
            try {
                code = connection.getResponseCode();
            } catch (IOException | RuntimeException error) {
                connection.disconnect();
                throw new Safe("网络请求失败");
            }
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (hop >= MAX_REDIRECTS) throw new DownloadProblem("跳转次数超过限制");
                url = redirect(url, location);
                continue;
            }
            return connection;
        }
    }

    private static URI redirect(URI current, String location) throws IOException {
        if (location == null || location.isEmpty() || location.length() > 8192) {
            throw new DownloadProblem("跳转地址无效");
        }
        URI next;
        try {
            next = current.resolve(new URI(location));
        } catch (URISyntaxException | IllegalArgumentException error) {
            throw new DownloadProblem("跳转地址无效");
        }
        String host = next.getHost();
        if (!"https".equals(next.getScheme()) || host == null || next.getRawUserInfo() != null
                || next.getRawFragment() != null
                || !(host.equals(next.getRawAuthority()) || (host + ":443").equals(next.getRawAuthority()))) {
            throw new DownloadProblem("跳转超出许可范围");
        }
        return next;
    }

    // 目标主机解析出的地址只要有一个落在回环、私有、链路本地或多播范围就拒绝，避免被借去探测内网。
    private static void requirePublicHost(URI uri) throws IOException {
        String host = uri.getHost();
        if (host == null || host.isEmpty()) throw new DownloadProblem("下载地址无效");
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException | SecurityException error) {
            throw new Safe("无法解析下载主机");
        }
        if (addresses.length == 0) throw new Safe("无法解析下载主机");
        for (InetAddress address : addresses) {
            if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                    || address.isSiteLocalAddress() || address.isMulticastAddress()
                    || blocked(address.getAddress())) {
                throw new DownloadProblem("下载地址指向内网地址");
            }
        }
    }

    private static boolean blocked(byte[] bytes) {
        if (bytes.length == 16) {
            if ((bytes[0] & 0xfe) == 0xfc) return true; // IPv6 唯一本地地址 fc00::/7
            boolean prefix = true;
            for (int index = 0; index < 10; index++) {
                if (bytes[index] != 0) {
                    prefix = false;
                    break;
                }
            }
            // IPv4 映射（::ffff:a.b.c.d）与兼容（::a.b.c.d）地址按内嵌 IPv4 判定。
            if (prefix && ((bytes[10] & 0xff) == 0xff ? (bytes[11] & 0xff) == 0xff : bytes[10] == 0 && bytes[11] == 0)) {
                return blockedV4(bytes, 12);
            }
            return false;
        }
        return blockedV4(bytes, 0);
    }

    private static boolean blockedV4(byte[] bytes, int offset) {
        int first = bytes[offset] & 0xff;
        int second = bytes[offset + 1] & 0xff;
        if (first == 0 || first == 10 || first == 127 || first >= 224) return true;
        if (first == 169 && second == 254) return true;
        if (first == 172 && second >= 16 && second <= 31) return true;
        if (first == 192 && second == 168) return true;
        return first == 100 && second >= 64 && second <= 127; // 运营商级 NAT 100.64/10 同样不是公网地址
    }

    private static byte[] fetch(URI url, String accept, int limit, long deadline) throws IOException {
        HttpsURLConnection connection = open(url, accept, deadline, null);
        try {
            int code = connection.getResponseCode();
            if (code == 429 || (code == 403 && "0".equals(connection.getHeaderField("X-RateLimit-Remaining")))) {
                throw new RateLimited("GitHub 接口请求受限");
            }
            if (code == 404) throw new NoRelease();
            if (code != 200) throw new Safe("服务器返回状态码 " + code);
            if (connection.getContentLengthLong() > limit) throw new Safe("响应超过大小限制");
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    checkDeadline(deadline);
                    if (output.size() + count > limit) throw new Safe("响应超过大小限制");
                    output.write(buffer, 0, count);
                }
                checkDeadline(deadline);
                return output.toByteArray();
            }
        } catch (Safe error) {
            throw error;
        } catch (java.net.SocketTimeoutException error) {
            throw new Safe("读取超时");
        } catch (IOException | RuntimeException error) {
            throw new Safe("网络请求失败");
        } finally {
            connection.disconnect();
        }
    }

    private static long deadline(long millis) {
        return SystemClock.elapsedRealtime() + millis;
    }

    // 清单有两条路径：优先 GitHub API，被限流或失败时改用发行页跳转。
    private static Release readManifest(boolean mygo) throws IOException {
        String apk = mygo ? APK_NAME_MYGO : APK_NAME_RUST;
        IOException apiError;
        boolean limited = false;
        try {
            return readManifestFromApi(apk);
        } catch (RateLimited error) {
            limited = true;
            apiError = error;
        } catch (Safe error) {
            apiError = error;
        }
        Log.w(TAG, "接口通道失败，改用发行页通道：" + apiError.getMessage());
        try {
            return readManifestFromRedirect(apk);
        } catch (Safe error) {
            if (apiError instanceof NoRelease && error instanceof NoRelease) return null;
            if (limited) {
                throw new RateLimited("GitHub 接口请求受限，发行页通道也失败：" + error.getMessage());
            }
            throw new Safe("无法读取 GitHub 更新信息（接口：" + apiError.getMessage()
                    + "；发行页：" + error.getMessage() + "）");
        }
    }

    private static Release readManifestFromApi(String apk) throws IOException {
        byte[] data = fetch(API_LATEST, "application/vnd.github+json", MAX_API, deadline(16_000));
        ApiRelease api = parseApi(data);
        if (api.draft || api.prerelease) throw new Safe("GitHub 最新发行不是正式版");
        if (api.tag == null || !api.tag.matches(TAG_PATTERN)) throw new Safe("GitHub 发行标签无效");
        Asset apkAsset = api.assets.get(apk);
        Asset jsonAsset = api.assets.get(apk + ".json");
        if (apkAsset == null || jsonAsset == null) throw new Safe("GitHub 发行缺少更新附件");
        if (apkAsset.size <= 0 || apkAsset.size > MAX_APK) throw new Safe("安装包大小无效");
        Map<String, Object> fields = readAssetManifest(api.tag, apk + ".json", jsonAsset.digest);
        Release release = new Release(fields, api.tag.substring(1), apkAsset.size, api.notes, apk);
        Log.i(TAG, "接口通道标签 " + api.tag);
        // 附件自带摘要时，用它核对清单里的摘要，下载后再核对安装包摘要。
        if (apkAsset.digest != null && !apkAsset.digest.equals("sha256:" + release.sha)) {
            throw new Safe("发行附件摘要与清单不一致");
        }
        return release;
    }

    // 备用通道：发行页跳转。GitHub 直连的 releases/latest 先试，连接失败、超时或不是跳转状态码就
    // 依次试每个加速源前缀加同一个地址；只认第一跳的 Location，不解析 HTML，也不跟随跳转。
    private static Release readManifestFromRedirect(String apk) throws IOException {
        String tag = null;
        Safe last = null;
        long deadline = deadline(RELEASE_PAGE_BUDGET_MS);
        for (String prefix : DOWNLOAD_SOURCES) {
            try {
                tag = readTagFromReleasePage(URI.create(prefix + RELEASE_LATEST), deadline);
                Log.i(TAG, "发行页通道标签 " + tag + "（" + hostOf(prefix) + "）");
                break;
            } catch (NoRelease error) {
                // 只有 GitHub 直连的 404 才表示确实没有发行；加速源的 404 只当作这个源不可用。
                if (prefix.isEmpty()) throw error;
                Log.w(TAG, "发行页读取失败 " + hostOf(prefix) + "：暂无发行");
                last = new Safe("发行页返回状态码 404");
            } catch (Safe error) {
                Log.w(TAG, "发行页读取失败 " + hostOf(prefix) + "：" + error.getMessage());
                last = error;
            }
        }
        if (tag == null) throw last == null ? new Safe("无法读取发行页") : last;
        // 发行页通道拿不到发行说明，也拿不到附件摘要。清单附件此时不可信，
        // 只按下面同样的字段校验解析，安装包仍由固定签名证书兜底。
        Map<String, Object> fields = readAssetManifestRanked(tag, apk);
        return new Release(fields, tag.substring(1), -1, "", apk);
    }

    private static String readTagFromReleasePage(URI url, long deadline) throws IOException {
        requirePublicHost(url);
        HttpsURLConnection connection;
        try {
            connection = connect(url, "*/*", deadline);
        } catch (Safe error) {
            throw error;
        } catch (IOException | RuntimeException error) {
            throw new Safe("无法连接发行页");
        }
        String location;
        try {
            int code = connection.getResponseCode();
            if (code == 404) throw new NoRelease();
            if (code != 301 && code != 302 && code != 303 && code != 307 && code != 308) {
                if (code == 429 || (code == 403 && "0".equals(connection.getHeaderField("X-RateLimit-Remaining")))) {
                    throw new RateLimited("GitHub 发行页请求受限");
                }
                throw new Safe("发行页未返回跳转，状态码 " + code);
            }
            location = connection.getHeaderField("Location");
        } catch (Safe error) {
            throw error;
        } catch (java.net.SocketTimeoutException error) {
            throw new Safe("读取发行页超时");
        } catch (IOException | RuntimeException error) {
            throw new Safe("无法读取发行页");
        } finally {
            connection.disconnect();
        }
        return tagFromLocation(url, location);
    }

    // Location 必须是 https、无用户信息、无片段、主机解析到公网地址，路径以发行标签结尾。
    // 加速源会把完整的 GitHub 地址接在它自己的路径后面，两种形态都要能取出标签。
    private static String tagFromLocation(URI base, String location) throws IOException {
        if (location == null || location.isEmpty() || location.length() > 8192) {
            throw new Safe("发行页跳转地址无效");
        }
        URI next;
        try {
            next = base.resolve(new URI(location));
        } catch (URISyntaxException | IllegalArgumentException error) {
            throw new Safe("发行页跳转地址无效");
        }
        String host = next.getHost();
        if (!"https".equals(next.getScheme()) || host == null || next.getRawUserInfo() != null
                || next.getRawFragment() != null
                || !(host.equals(next.getRawAuthority()) || (host + ":443").equals(next.getRawAuthority()))) {
            throw new Safe("发行页跳转超出许可范围");
        }
        requirePublicHost(next);
        String path = next.getRawPath();
        String marker = "/" + REPO + "/releases/tag/";
        int at = path == null ? -1 : path.lastIndexOf(marker);
        if (at < 0) throw new Safe("发行页跳转不是版本标签");
        String tag = path.substring(at + marker.length());
        if (!tag.matches(TAG_PATTERN)) throw new Safe("发行标签无效");
        return tag;
    }

    // 读取 .apk.json。API 给出附件摘要时可以走加速源并按摘要核对，否则只允许 GitHub 直连。
    private static Map<String, Object> readAssetManifest(String tag, String name, String digest)
            throws IOException {
        String url = RELEASE_ROOT + "download/" + tag + "/" + name;
        List<String> prefixes = new ArrayList<>();
        prefixes.add("");
        if (digest != null && digest.matches("sha256:[0-9a-f]{64}")) {
            prefixes.addAll(Arrays.asList(DOWNLOAD_SOURCES).subList(1, DOWNLOAD_SOURCES.length));
        }
        for (String prefix : prefixes) {
            try {
                byte[] data = fetch(URI.create(prefix + url), "application/json", MAX_MANIFEST, deadline(16_000));
                if (digest != null && !digest.equals("sha256:" + sha256Hex(data))) continue;
                return parseObject(data);
            } catch (Safe error) {
                Log.w(TAG, "清单附件读取失败 " + hostOf(prefix) + "：" + error.getMessage());
            }
        }
        throw new Safe("无法读取更新清单附件");
    }

    // 备用通道的 .apk.json：按测速顺序依次试直连和各加速源，取第一个能解析成合法清单的。
    // 清单内容不可信，所以解析和字段校验与接口通道完全一样（版本、构建号、摘要），
    // 装错包由安装前的固定签名证书校验兜底。
    private static Map<String, Object> readAssetManifestRanked(String tag, String apk) throws IOException {
        String base = RELEASE_ROOT + "download/" + tag + "/";
        long deadline = deadline(MANIFEST_BUDGET_MS);
        Safe last = null;
        for (Source candidate : rankSources(base + apk)) {
            try {
                byte[] data = fetch(URI.create(candidate.prefix + base + apk + ".json"),
                        "application/json", MAX_MANIFEST, deadline);
                Map<String, Object> fields = parseObject(data);
                Log.i(TAG, "清单附件读取成功 " + candidate.host);
                return fields;
            } catch (Safe error) {
                last = error;
                Log.w(TAG, "清单附件读取失败 " + candidate.host + "：" + error.getMessage());
            }
        }
        throw new Safe("无法读取更新清单附件" + (last == null ? "" : "：" + last.getMessage()));
    }

    private static String hostOf(String prefix) {
        if (prefix.isEmpty()) return "github.com";
        String host = URI.create(prefix).getHost();
        return host == null ? prefix : host;
    }

    private static final class Asset {
        String name;
        long size = -1;
        String digest;
    }

    private static final class ApiRelease {
        boolean draft;
        boolean prerelease;
        String tag;
        String notes = "";
        final Map<String, Asset> assets = new HashMap<>();
    }

    private static ApiRelease parseApi(byte[] bytes) throws IOException {
        String json = decodeUtf8(bytes);
        ApiRelease release = new ApiRelease();
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.beginObject();
            while (reader.hasNext()) {
                switch (reader.nextName()) {
                    case "draft":
                        release.draft = reader.nextBoolean();
                        break;
                    case "prerelease":
                        release.prerelease = reader.nextBoolean();
                        break;
                    case "tag_name":
                        release.tag = stringOrNull(reader);
                        break;
                    case "body":
                        String notes = stringOrNull(reader);
                        release.notes = notes == null ? "" : notes;
                        break;
                    case "assets":
                        readAssets(reader, release.assets);
                        break;
                    default:
                        reader.skipValue();
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException();
        } catch (IOException | IllegalStateException | NumberFormatException error) {
            throw new Safe("GitHub 发行信息格式无效");
        }
        return release;
    }

    private static void readAssets(JsonReader reader, Map<String, Asset> assets) throws IOException {
        reader.beginArray();
        while (reader.hasNext()) {
            Asset asset = new Asset();
            reader.beginObject();
            while (reader.hasNext()) {
                switch (reader.nextName()) {
                    case "name":
                        asset.name = stringOrNull(reader);
                        break;
                    case "size":
                        asset.size = reader.nextLong();
                        break;
                    case "digest":
                        asset.digest = stringOrNull(reader);
                        break;
                    default:
                        reader.skipValue();
                }
            }
            reader.endObject();
            if (asset.name == null || assets.containsKey(asset.name)) throw new IOException();
            assets.put(asset.name, asset);
        }
        reader.endArray();
    }

    private static String stringOrNull(JsonReader reader) throws IOException {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull();
            return null;
        }
        return reader.nextString();
    }

    private static String decodeUtf8(byte[] bytes) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException error) {
            throw new Safe("响应不是有效的 UTF-8 文本");
        }
    }

    private static Map<String, Object> parseObject(byte[] bytes) throws IOException {
        String json = decodeUtf8(bytes);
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
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException();
        } catch (IOException | IllegalStateException error) {
            throw new Safe("更新清单格式无效");
        }
        return fields;
    }

    private static final class Release {
        final long code, size;
        final String version, notes, sha, tag, apk;

        Release(Map<String, Object> fields, String version, long size, String notes, String apk)
                throws IOException {
            Object code = fields.get("versionCode");
            if (!(code instanceof Long) || (Long) code <= 0) throw new Safe("更新清单构建号无效");
            this.code = (Long) code;
            Object sha = fields.get("sha256");
            if (!(sha instanceof String) || !((String) sha).matches("[0-9a-f]{64}")) {
                throw new Safe("更新清单摘要无效");
            }
            this.sha = (String) sha;
            if (!version.equals(fields.get("version"))) throw new Safe("发行标签与清单版本不一致");
            this.version = version;
            this.tag = "v" + version;
            this.size = size;
            this.notes = notes == null ? "" : notes;
            this.apk = apk;
        }
    }

    private static final class Source {
        final String prefix, host;
        final long millis;

        Source(String prefix, long millis) {
            this.prefix = prefix;
            this.host = hostOf(prefix);
            this.millis = millis;
        }
    }

    // 对每个源并发发一个 256 KiB 的 Range 请求，总限时 5 秒，按耗时排序。
    private static List<Source> rankSources(String url) {
        ExecutorService pool = Executors.newFixedThreadPool(DOWNLOAD_SOURCES.length);
        List<Future<Source>> futures = new ArrayList<>();
        for (String prefix : DOWNLOAD_SOURCES) {
            futures.add(pool.submit(() -> probe(prefix, url)));
        }
        pool.shutdown();
        List<Source> sources = new ArrayList<>();
        for (int index = 0; index < futures.size(); index++) {
            Source measured = null;
            try {
                measured = futures.get(index).get(PROBE_DEADLINE_MS + 2000, TimeUnit.MILLISECONDS);
            } catch (Exception error) {
                measured = null;
            }
            sources.add(measured == null ? new Source(DOWNLOAD_SOURCES[index], Long.MAX_VALUE) : measured);
        }
        pool.shutdownNow();
        sources.sort(Comparator.comparingLong((Source candidate) -> candidate.millis));
        StringBuilder order = new StringBuilder();
        for (Source candidate : sources) {
            order.append(candidate.host).append('=')
                    .append(candidate.millis == Long.MAX_VALUE ? "失败" : candidate.millis + "ms").append(' ');
        }
        Log.i(TAG, "测速排序 " + order.toString().trim());
        return sources;
    }

    private static Source probe(String prefix, String url) {
        long start = SystemClock.elapsedRealtime();
        long deadline = start + PROBE_DEADLINE_MS;
        try {
            HttpsURLConnection connection = open(URI.create(prefix + url), "*/*", deadline,
                    "bytes=0-" + (PROBE_BYTES - 1));
            try {
                if (connection.getResponseCode() != 206) return null;
                if (connection.getContentLengthLong() != PROBE_BYTES) return null;
                try (InputStream input = connection.getInputStream()) {
                    byte[] buffer = new byte[32 * 1024];
                    int total = 0;
                    int count;
                    while (total < PROBE_BYTES && (count = input.read(buffer)) != -1) {
                        if (SystemClock.elapsedRealtime() >= deadline) return null;
                        total += count;
                    }
                    if (total != PROBE_BYTES) return null;
                }
                return new Source(prefix, SystemClock.elapsedRealtime() - start);
            } finally {
                connection.disconnect();
            }
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    private static void download(Release release, File file) throws Exception {
        long deadline = deadline(300_000);
        String url = RELEASE_ROOT + "download/" + release.tag + "/" + release.apk;
        List<Source> order = rankSources(url);
        Safe last = null;
        for (Source candidate : order) {
            checkDownload(deadline);
            source = candidate.host;
            Log.i(TAG, "使用下载源 " + candidate.host);
            try {
                downloadFrom(candidate.prefix + url, release, file, deadline);
                Log.i(TAG, "下载完成 " + candidate.host);
                return;
            } catch (Safe error) {
                if (cancelled) throw error;
                last = error;
                Log.w(TAG, "下载源失败 " + candidate.host + "：" + error.getMessage());
            }
        }
        throw new Safe("所有下载源都失败" + (last == null ? "" : "：" + last.getMessage()));
    }

    private static void downloadFrom(String url, Release release, File file, long deadline) throws Exception {
        HttpsURLConnection connection = open(URI.create(url), "*/*", deadline, null);
        try {
            int code = connection.getResponseCode();
            checkDownload(deadline);
            if (code != 200) throw new Safe("下载源返回状态码 " + code);
            long declared = connection.getContentLengthLong();
            if (release.size > 0 && declared >= 0 && declared != release.size) {
                throw new DownloadProblem("安装包长度不一致");
            }
            long expected = release.size > 0 ? release.size : declared;
            if (expected > MAX_APK) throw new DownloadProblem("安装包超过下载上限");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = connection.getInputStream();
                 OutputStream output = new FileOutputStream(file)) {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    checkDownload(deadline);
                    total += count;
                    if (expected > 0 && total > expected) throw new DownloadProblem("安装包长度超过清单值");
                    if (total > MAX_APK) throw new DownloadProblem("安装包超过下载上限");
                    output.write(buffer, 0, count);
                    digest.update(buffer, 0, count);
                    if (expected > 0) progress = (int) (total * 100 / expected);
                }
                checkDownload(deadline);
                if (expected > 0 && total != expected) throw new DownloadProblem("安装包长度不一致");
                if (declared >= 0 && total != declared) throw new DownloadProblem("安装包长度不一致");
            }
            if (!release.sha.equals(hex(digest.digest()))) throw new DownloadProblem("安装包摘要不一致");
        } catch (Safe error) {
            throw error;
        } catch (java.net.SocketTimeoutException error) {
            throw new Safe("下载安装包超时");
        } catch (IOException | RuntimeException error) {
            // HTTP 实现的异常可能包含临时 URL。
            throw new Safe("下载安装包失败");
        } finally {
            connection.disconnect();
        }
    }

    private static String sha256Hex(byte[] data) throws IOException {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new Safe("无法计算摘要");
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

    private static void verifyArchive(PackageManager pm, Release release, File file, long installedCode,
            boolean mygo) throws Exception {
        PackageInfo archive = pm.getPackageArchiveInfo(file.getPath(), SIGNING_FLAGS);
        if (archive == null || !PACKAGE.equals(archive.packageName)
                || !release.version.equals(archive.versionName)
                || versionCode(archive) != release.code || versionCode(archive) <= installedCode) {
            throw new IOException("安装包的包名、版本或构建号不匹配");
        }
        requireTrustedSigner(archive);
        boolean hasNativeLibrary = false;
        boolean hasMygoLibrary = false;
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
                if (name.equals("lib/" + ABI + "/libmygoapp.so")) hasMygoLibrary = true;
            }
        }
        if (!hasNativeLibrary) throw new IOException("安装包缺少 arm64-v8a 原生库");
        if (mygo && !hasMygoLibrary) throw new IOException("安装包不是 MyGo 版");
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
