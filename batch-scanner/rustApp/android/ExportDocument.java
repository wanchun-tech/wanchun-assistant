package com.piliang.batch.rusthost;

import android.app.Activity;
import android.app.Fragment;
import android.app.FragmentManager;
import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;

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
}
