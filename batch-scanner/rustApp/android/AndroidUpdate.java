package com.piliang.batch.rusthost;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

public final class AndroidUpdate {
    private static final String STABLE_PACKAGE = "com.piliang.batch";
    private static final String PREVIEW_PACKAGE = "com.piliang.batch.preview";
    private static final String METADATA_PREFIX = "com.piliang.batch.update.";
    private static final String FEISHU_HOST = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.feishu\\.cn";
    private static final String MANIFEST_PATH = "/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_.-]+\\.json";
    private static final String FEISHU_PATH = "/docx/[A-Za-z0-9]+/?";
    private static final int MAX_MANIFEST_BYTES = 32 * 1024;
    private static Release available;

    private AndroidUpdate() {}

    @SuppressWarnings("deprecation")
    public static synchronized String update(Context context, boolean open) throws Exception {
        String packageName = context.getPackageName();
        if (PREVIEW_PACKAGE.equals(packageName)) {
            String message = ExportDocument.updatePreview(context, open);
            if (open) return status("opened").put("message", message).toString();
            return message.isEmpty() ? status("current").toString()
                    : status("available").put("version", message).put("notes", "")
                            .put("browser", false).toString();
        }
        if (!STABLE_PACKAGE.equals(packageName)) throw new IOException("没有对应的更新通道");

        if (!open) available = null;
        PackageManager manager = context.getPackageManager();
        Bundle config = manager.getApplicationInfo(packageName, PackageManager.GET_META_DATA).metaData;
        String manifestUrl = config == null ? null : config.getString(METADATA_PREFIX + "MANIFEST_URL");
        String feishuHost = config == null ? null : config.getString(METADATA_PREFIX + "FEISHU_HOST");
        String abi = config == null ? null : config.getString(METADATA_PREFIX + "ABI");
        if (manifestUrl == null && feishuHost == null && abi == null) return status("unconfigured").toString();
        URI endpoint = httpsUri(manifestUrl);
        if (endpoint == null || !endpoint.getRawPath().matches(MANIFEST_PATH)
                || feishuHost == null || !feishuHost.matches(FEISHU_HOST)
                || abi == null || !abi.matches("arm64-v8a|armeabi-v7a|x86_64")) {
            throw new IOException("正式更新配置无效");
        }
        PackageInfo installed = manager.getPackageInfo(packageName, 0);
        long installedCode = Build.VERSION.SDK_INT >= 28 ? installed.getLongVersionCode() : installed.versionCode;
        if (open) {
            if (available == null || available.code <= installedCode) throw new IOException("请重新检查更新");
            openBrowser(context, available.page);
            return status("opened").put("message", "已请求在浏览器打开飞书发行页").toString();
        }

        Release release = new Release(readManifest(endpoint), abi, feishuHost);
        if (release.code <= installedCode) return status("current").toString();
        available = release;
        return status("available").put("version", release.version).put("notes", release.notes)
                .put("browser", true).toString();
    }

    private static JSONObject status(String status) throws JSONException {
        return new JSONObject().put("status", status);
    }

    private static URI httpsUri(String value) {
        if (value == null || value.length() > 2048) return null;
        try {
            URI uri = new URI(value);
            String host = uri.getHost();
            if (!"https".equals(uri.getScheme()) || host == null
                    || !host.matches("[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.[a-z][a-z0-9-]*")
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || !uri.getRawAuthority().equals(host + (uri.getPort() == 443 ? ":443" : ""))) return null;
            return uri;
        } catch (URISyntaxException error) {
            return null;
        }
    }

    private static JSONObject readManifest(URI endpoint) throws IOException {
        HttpsURLConnection connection;
        try {
            connection = (HttpsURLConnection) endpoint.toURL().openConnection();
        } catch (IOException error) {
            throw new IOException("网络连接失败，请稍后重试");
        }
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Cache-Control", "no-cache");
        int status;
        byte[] data = null;
        try {
            long deadline = SystemClock.elapsedRealtime() + 16000;
            status = connection.getResponseCode();
            if (status == 200) {
                try (InputStream input = connection.getInputStream();
                     ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[4096];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        if (SystemClock.elapsedRealtime() > deadline) throw new IOException("读取超时");
                        if (output.size() + count > MAX_MANIFEST_BYTES) break;
                        output.write(buffer, 0, count);
                    }
                    if (count == -1) data = output.toByteArray();
                }
            }
        } catch (IOException error) {
            throw new IOException("网络连接失败或读取超时，请稍后重试");
        } finally {
            connection.disconnect();
        }
        if (status >= 300 && status < 400) throw new IOException("更新清单地址返回跳转");
        if (status == 401 || status == 403) throw new IOException("无权访问更新清单");
        if (status == 404) throw new IOException("更新清单不存在");
        if (status == 429) throw new IOException("更新请求过多，请稍后重试");
        if (status != 200) throw new IOException("更新服务返回状态码 " + status);
        if (data == null) throw new IOException("更新清单超过大小限制");
        try {
            JSONTokener json = new JSONTokener(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString());
            Object value = json.nextValue();
            if (value instanceof JSONObject && json.nextClean() == 0) return (JSONObject) value;
        } catch (JSONException | java.nio.charset.CharacterCodingException error) {
            throw new IOException("更新清单格式无效");
        }
        throw new IOException("更新清单格式无效");
    }

    private static void openBrowser(Context context, URI page) throws IOException {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(page.toASCIIString()))
                .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        // 按通用 HTTPS 浏览能力选应用，避免交给绑定该域名的应用链接处理器。
        intent.setSelector(new Intent(Intent.ACTION_VIEW, Uri.parse("https:"))
                .addCategory(Intent.CATEGORY_BROWSABLE));
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException error) {
            throw new IOException("无法打开浏览器，请确认设备已安装可用浏览器");
        }
    }

    private static final class Release {
        final long code;
        final String version;
        final String notes;
        final URI page;

        Release(JSONObject json, String abi, String feishuHost) throws IOException {
            if (!STABLE_PACKAGE.equals(json.opt("packageName")) || !"stable".equals(json.opt("channel"))
                    || !abi.equals(json.opt("abi"))) throw new IOException("更新清单的包名、通道或架构不匹配");
            Object value = json.opt("versionCode");
            if (!(value instanceof Integer) && !(value instanceof Long)) throw new IOException("更新构建号无效");
            code = ((Number) value).longValue();
            if (code <= 0) throw new IOException("更新构建号无效");
            version = requiredText(json, "version", 80);
            if (version.matches("(?s).*\\p{Cntrl}.*")) throw new IOException("更新版本名无效");
            notes = requiredText(json, "notes", 4000);
            page = httpsUri(requiredText(json, "releasePage", 2048));
            if (page == null || !feishuHost.equals(page.getHost()) || !page.getRawPath().matches(FEISHU_PATH)) {
                throw new IOException("飞书发行页地址不符合配置");
            }
        }

        private static String requiredText(JSONObject json, String field, int maxLength) throws IOException {
            Object value = json.opt(field);
            if (!(value instanceof String)) throw new IOException("更新清单字段无效：" + field);
            String text = (String) value;
            if (text.trim().isEmpty() || text.length() > maxLength) throw new IOException("更新清单字段无效：" + field);
            return text;
        }
    }
}
