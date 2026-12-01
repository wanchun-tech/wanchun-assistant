package com.piliang.batch.rusthost;

import android.app.Activity;
import android.app.Fragment;
import android.app.FragmentManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLConnection;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import org.json.JSONArray;
import org.json.JSONObject;

@SuppressWarnings("deprecation")
public final class ExportDocument extends Fragment {
    private static final String TAG = "com.piliang.batch.rusthost.ExportDocument";
    private static final int REQUEST = 1;
    private File source;

    public static void start(Activity activity, String path) {
        File file = new File(path);
        activity.runOnUiThread(() -> {
            FragmentManager fragments = activity.getFragmentManager();
            if (fragments.isStateSaved() || activity.isFinishing()) {
                complete(file, false, "应用当前无法打开文件选择器");
                return;
            }
            ExportDocument export = (ExportDocument) fragments.findFragmentByTag(TAG);
            try {
                if (export == null) {
                    export = new ExportDocument();
                    fragments.beginTransaction().add(export, TAG).commitNow();
                }
                export.source = file;
                export.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                        .putExtra(Intent.EXTRA_TITLE, file.getName()), REQUEST);
            } catch (RuntimeException error) {
                if (export != null) export.source = null;
                complete(file, false, "打开文件选择器失败：" + error);
            }
        });
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        setRetainInstance(true);
    }

    @Override
    public void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQUEST || source == null) return;
        File file = source;
        source = null;
        if (result != Activity.RESULT_OK) {
            complete(file, false, null);
            return;
        }
        Uri destination = data == null ? null : data.getData();
        if (destination == null) {
            complete(file, false, "文件选择器没有返回保存地址");
            return;
        }
        ContentResolver resolver = getActivity().getContentResolver();
        new Thread(() -> {
            try (FileInputStream input = new FileInputStream(file);
                 OutputStream output = resolver.openOutputStream(destination, "wt")) {
                if (output == null) throw new IOException("无法打开目标文件");
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    output.write(buffer, 0, count);
                }
            } catch (IOException | SecurityException error) {
                complete(file, false, "写入文件失败：" + error);
                return;
            }
            complete(file, true, null);
        }).start();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (source != null) complete(source, false, null);
    }

    private static void complete(File file, boolean saved, String error) {
        file.delete();
        nativeResult(saved, error);
    }

    private static native void nativeResult(boolean saved, String error);

    private static final String RELEASES =
            "https://api.github.com/repos/wanchun-tech/wanchun-assistant/releases?per_page=100";

    private static final class Update {
        final String url, version, sha256;
        final long code;

        Update(String url, JSONObject metadata) throws Exception {
            this.url = url;
            version = metadata.getString("version");
            code = metadata.getLong("versionCode");
            sha256 = metadata.getString("sha256");
            if (!sha256.matches("[0-9a-f]{64}")) throw new IOException("更新摘要格式错误");
        }
    }

    private static Update available;

    public static synchronized String update(Context context, boolean install) throws Exception {
        PackageManager pm = context.getPackageManager();
        String id = context.getPackageName();
        boolean preview = id.equals("com.piliang.batch.preview");
        if (!preview && !id.equals("com.piliang.batch")) throw new IOException("没有对应的更新通道");
        int flags = Build.VERSION.SDK_INT >= 28
                ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo installed = pm.getPackageInfo(id, flags);
        if (!install) {
            available = null;
            long newestCode = versionCode(installed);
            Update newest = null;
            String apk = "wanchun-assistant-rust-" + Build.CPU_ABI + (preview ? "-preview" : "") + ".apk";
            JSONArray releases = new JSONArray(readText(RELEASES));
            for (int i = 0; i < releases.length(); i++) {
                JSONObject release = releases.getJSONObject(i);
                if (release.getBoolean("draft") || release.getBoolean("prerelease") != preview) continue;
                JSONArray assets = release.getJSONArray("assets");
                String apkUrl = null, metadataUrl = null;
                for (int j = 0; j < assets.length(); j++) {
                    JSONObject asset = assets.getJSONObject(j);
                    String name = asset.getString("name");
                    if (name.equals(apk)) apkUrl = asset.getString("browser_download_url");
                    if (name.equals(apk + ".json")) metadataUrl = asset.getString("browser_download_url");
                }
                if (apkUrl == null || metadataUrl == null) continue;
                Update candidate = new Update(apkUrl, new JSONObject(readText(metadataUrl)));
                if (candidate.code > newestCode) {
                    newestCode = candidate.code;
                    newest = candidate;
                }
            }
            available = newest;
            return newest == null ? "" : newest.version;
        }

        Update candidate = available;
        if (candidate == null || candidate.code <= versionCode(installed)) {
            throw new IOException("请重新检查更新");
        }
        if (!pm.canRequestPackageInstalls()) {
            context.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + id)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return "允许安装后，返回应用再点「更新」";
        }
        File file = File.createTempFile("update-", ".apk", context.getCacheDir());
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            try (InputStream input = new DigestInputStream(open(candidate.url), sha);
                 OutputStream output = new FileOutputStream(file)) {
                copy(input, output);
            }
            StringBuilder digest = new StringBuilder();
            for (byte b : sha.digest()) digest.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            if (!candidate.sha256.contentEquals(digest)) throw new IOException("安装包摘要不一致");
            PackageInfo apk = pm.getPackageArchiveInfo(file.getPath(), flags);
            if (apk == null || !id.equals(apk.packageName) || versionCode(apk) != candidate.code
                    || !candidate.version.equals(apk.versionName)
                    || !Arrays.equals(signers(installed), signers(apk))) {
                throw new IOException("安装包的包名、版本或签名不匹配");
            }
            return install(context, file, id);
        } finally {
            file.delete();
        }
    }

    private static InputStream open(String url) throws IOException {
        URLConnection connection = new URL(url).openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(15000);
        return connection.getInputStream();
    }

    private static String readText(String url) throws IOException {
        try (InputStream input = open(url)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            copy(input, output);
            return output.toString("UTF-8");
        }
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
    }

    private static long versionCode(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static Signature[] signers(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.signingInfo.getApkContentsSigners() : info.signatures;
    }

    private static String install(Context context, File file, String id) throws Exception {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(id);
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        }
        int sessionId = installer.createSession(params);
        String action = id + ".UPDATE_INSTALL." + sessionId;
        CompletableFuture<String> result = new CompletableFuture<>();
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context receiverContext, Intent intent) {
                int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirmation = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                    try {
                        context.startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (RuntimeException error) {
                        result.completeExceptionally(error);
                    }
                } else if (status == PackageInstaller.STATUS_SUCCESS) {
                    result.complete("更新已安装");
                } else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
                    result.complete("已取消安装");
                } else {
                    result.complete("安装失败：" + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
                }
            }
        };
        boolean registered = false, finished = false;
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            try (InputStream input = new FileInputStream(file);
                 OutputStream output = session.openWrite("base.apk", 0, file.length())) {
                copy(input, output);
                session.fsync(output);
            }
            IntentFilter filter = new IntentFilter(action);
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                context.registerReceiver(receiver, filter, id + ".UPDATE_RESULT", null);
            }
            registered = true;
            Intent callback = new Intent(action).setPackage(id);
            PendingIntent pending = PendingIntent.getBroadcast(context, sessionId, callback,
                    Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            try {
                session.commit(pending.getIntentSender());
                String message = result.get();
                finished = true;
                return message;
            } finally {
                pending.cancel();
            }
        } finally {
            if (registered) context.unregisterReceiver(receiver);
            if (!finished) installer.abandonSession(sessionId);
        }
    }
}
