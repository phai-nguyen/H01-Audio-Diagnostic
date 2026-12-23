package com.h01.audiodiagnostic;

import android.app.Activity;
import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.content.FileProvider;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.zip.*;

public class MainActivity extends Activity {
    private TextView status;
    private File root;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private static final String LOG_PID = "logcat.pid";

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        root = new File(getExternalFilesDir(null), "reports");
        if (!root.exists()) root.mkdirs();
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(10, 8, 10, 8);
        TextView heading = new TextView(this);
        heading.setText("H01 Audio Diagnostic V1.4");
        heading.setTextSize(19);
        body.addView(heading);
        status = new TextView(this);
        status.setTextSize(13);
        status.setText("Chỉ đọc • Không sửa hệ thống\nBáo cáo: " + root.getAbsolutePath());
        body.addView(status);
        addButton(body, "1. Kiểm tra root + âm thanh", () -> runTask(() -> {
            File d = newSession("diagnostic");
            capture(d, false);
            return "Đã lưu kiểm tra: " + d.getName();
        }));
        addButton(body, "2. Bắt đầu ghi log", () -> runTask(() -> {
            File d = newSession("game-test");
            String path = new File(d, "logcat.txt").getAbsolutePath();
            String cmd = "nohup logcat -b all -v threadtime -T 1 -f " + quote(path) + " >/dev/null 2>&1 & echo $!";
            String result = shell("su", "-c", cmd);
            String kernelCmd = "nohup sh -c \"cat /dev/kmsg\" >" + quote(new File(d, "kernel_live.txt").getAbsolutePath()) + " 2>" + quote(new File(d, "kernel_live_error.txt").getAbsolutePath()) + " </dev/null & echo $!";
            String kernelPid = shell("su", "-c", kernelCmd).split("\\n")[0].trim();
            write(new File(d, "kernel.pid"), kernelPid);
            write(new File(d, LOG_PID), result.split("\\n")[0].trim());
            write(new File(d, "session_start.txt"), "Start time: " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(new Date()) + "\nBoot ID: " + shell("su", "-c", "cat /proc/sys/kernel/random/boot_id"));
            shell("su", "-c", "log -t H01AudioDiag GAME_TEST_START");
            runCapture(d, "graphics_before.txt", "getprop | grep -iE 'egl|gpu|render|adreno|vulkan'; dumpsys SurfaceFlinger | head -c 131072");
            runCapture(d, "kernel_before.txt", "dmesg | tail -n 500");
            write(new File(root, "latest-session.txt"), d.getAbsolutePath());
            capture(d, false);
            return "Đang thử ghi log. PID=" + result.trim() + "\nMở game để tái hiện lỗi. File: " + path;
        }));
        addButton(body, "3. Thu thập sau reboot", () -> runTask(() -> {
            File d = previousSession();
            if (d == null) d = newSession("post-reboot");
            capture(d, true);
            return "Đã thu thập GPU/kernel/watchdog/tombstones: " + d.getName();
        }));
        addButton(body, "4. Dừng ghi log", () -> runTask(() -> {
            File d = previousSession();
            if (d == null) return "Không tìm thấy phiên ghi log.";
            String pid = read(new File(d, LOG_PID)).trim();
            if (!pid.matches("[0-9]+")) return "Không có PID hợp lệ.";
            shell("su", "-c", "kill " + pid + " 2>/dev/null || true");
            String kernelPid = read(new File(d, "kernel.pid")).trim();
            if (kernelPid.matches("[0-9]+")) shell("su", "-c", "kill " + kernelPid + " 2>/dev/null || true");
            return "Đã yêu cầu dừng PID " + pid;
        }));
        addButton(body, "5. Chia sẻ ZIP gần nhất", () -> runTask(() -> {
            File d = previousSession();
            if (d == null) return "Chưa có phiên kiểm thử.";
            File zip = new File(root, d.getName() + ".zip");
            zip(d, zip);
            ui.post(() -> share(zip));
            return "Đã tạo: " + zip.getName();
        }));
        addButton(body, "6. Nén ZIP và lưu vào Download", () -> {
            if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1001);
                status.setText("Hãy cấp quyền bộ nhớ rồi bấm lại nút lưu ZIP.");
                return;
            }
            runTask(() -> {
                File d = previousSession();
                if (d == null) return "Chưa có phiên kiểm thử để nén.";
                File temp = new File(root, d.getName() + ".zip");
                zip(d, temp);
                String name = temp.getName();
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    values.put(MediaStore.MediaColumns.MIME_TYPE, "application/zip");
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) throw new IOException("Không tạo được file trong Download.");
                    try (InputStream in = new FileInputStream(temp); OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out == null) throw new IOException("Không mở được file đích.");
                        byte[] buffer = new byte[8192];
                        int n;
                        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                    }
                } else {
                    File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                    if (!downloads.exists() && !downloads.mkdirs()) throw new IOException("Không tạo được thư mục Download.");
                    File dest = new File(downloads, name);
                    try (InputStream in = new FileInputStream(temp); OutputStream out = new FileOutputStream(dest)) {
                        byte[] buffer = new byte[8192];
                        int n;
                        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                    }
                }
                return "Đã lưu ZIP vào Download: " + name + "\\n/storage/emulated/0/Download/" + name;
            });
        });
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        setContentView(scroll);
    }

    private void addButton(LinearLayout layout, String title, Runnable action) {
        Button b = new Button(this);
        b.setText(title);
        b.setAllCaps(false);
        b.setTextSize(14);
        layout.addView(b);
        b.setOnClickListener(v -> action.run());
    }
    private interface Job { String run() throws Exception; }
    private void runTask(Job job) {
        status.setText("Đang xử lý…");
        new Thread(() -> {
            String msg;
            try { msg = job.run(); }
            catch (Exception e) { msg = "Lỗi: " + e.toString(); }
            final String out = msg;
            ui.post(() -> status.setText(out));
        }).start();
    }
    private File newSession(String prefix) {
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        File d = new File(root, prefix + "-" + ts);
        d.mkdirs();
        write(new File(root, "latest-session.txt"), d.getAbsolutePath());
        return d;
    }
    private File previousSession() {
        String path = read(new File(root, "latest-session.txt")).trim();
        File d = new File(path);
        return path.startsWith(root.getAbsolutePath() + File.separator) && d.isDirectory() ? d : null;
    }
    private void capture(File d, boolean after) {
        runCapture(d, "root.txt", "id; getenforce; getprop ro.build.version.release; getprop ro.product.cpu.abilist");
        runCapture(d, "audio_properties.txt", "getprop | grep -iE 'audio|boot.reason|bootreason|init.svc'");
        runCapture(d, "alsa.txt", "cat /proc/asound/cards; cat /proc/asound/pcm; ls -la /dev/snd");
        runCapture(d, "audio_policy.txt", "dumpsys media.audio_policy");
        runCapture(d, "audio_flinger.txt", "dumpsys media.audio_flinger");
        runCapture(d, "audio_services.txt", "ps -A | grep -iE 'audio|media'; ls -l /vendor/lib/hw/*audio* /system/lib/hw/*audio* 2>/dev/null");
        runCapture(d, "sound_dt.txt", "tr '\\000' '\\n' </proc/device-tree/soc/sound/status 2>/dev/null; cat /proc/asound/cards");
        if (after) {
            runCapture(d, "graphics_after.txt", "getprop | grep -iE 'egl|gpu|render|adreno|vulkan'; dumpsys SurfaceFlinger | head -c 131072");
            runCapture(d, "kernel_after.txt", "dmesg | tail -n 500");
            runCapture(d, "watchdog.txt", "getprop | grep -iE 'watchdog|reboot|bootreason|boot.reason'; ls -la /data/system/watchdog* /data/anr 2>&1");
            runCapture(d, "tombstones_listing.txt", "ls -lat /data/tombstones 2>&1 | head -n 35");
            runCapture(d, "tombstones_recent.txt", "for f in $(ls -t /data/tombstones/tombstone_* 2>/dev/null | head -n 3); do echo ==== $f ====; head -c 131072 \"$f\"; done");
            runCapture(d, "anr_listing.txt", "ls -lat /data/anr 2>&1 | head -n 30");
            runCapture(d, "boot_reason.txt", "getprop sys.boot.reason; getprop ro.boot.bootreason; cat /proc/sys/kernel/random/boot_id");
            runCapture(d, "pstore_listing.txt", "ls -la /sys/fs/pstore /proc/last_kmsg 2>&1");
            runCapture(d, "last_kmsg.txt", "cat /proc/last_kmsg 2>&1 | head -c 1048576");
            runCapture(d, "pstore.txt", "for f in /sys/fs/pstore/*; do [ -f \"$f\" ] && { echo \"===== $f =====\"; head -c 1048576 \"$f\"; }; done");
            runCapture(d, "logcat_after.txt", "logcat -d -b all -v threadtime -t 1500");
        }
    }
    private void runCapture(File dir, String filename, String cmd) {
        write(new File(dir, filename), "COMMAND: " + cmd + "\n\n" + shell("su", "-c", cmd));
    }
    private String shell(String... args) {
        Process p = null;
        try {
            p = new ProcessBuilder(args).redirectErrorStream(true).start();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            InputStream in = p.getInputStream();
            byte[] buf = new byte[4096]; int n; int total = 0;
            while ((n = in.read(buf)) != -1 && total < 2_000_000) {
                out.write(buf, 0, n); total += n;
            }
            p.waitFor();
            return out.toString("UTF-8") + "\n[exit=" + p.exitValue() + "]";
        } catch (Exception e) { return "ERROR: " + e; }
        finally { if (p != null) p.destroy(); }
    }
    private static String quote(String s) { return "'" + s.replace("'", "'\\''") + "'"; }
    private static void write(File f, String data) {
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(data.getBytes("UTF-8")); }
        catch (IOException ignored) { }
    }
    private static String read(File f) {
        if (!f.isFile()) return "";
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[2048]; int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            return out.toString("UTF-8");
        } catch (IOException e) { return ""; }
    }
    private static void zip(File directory, File target) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(target))) {
            File[] files = directory.listFiles();
            if (files == null) return;
            byte[] b = new byte[8192];
            for (File f : files) {
                if (!f.isFile()) continue;
                out.putNextEntry(new ZipEntry(f.getName()));
                try (InputStream in = new FileInputStream(f)) {
                    int n; while ((n = in.read(b)) != -1) out.write(b, 0, n);
                }
                out.closeEntry();
            }
        }
    }
    private void share(File zip) {
        Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", zip);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("application/zip");
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(Intent.createChooser(send, "Chia sẻ báo cáo H01")); }
        catch (Exception e) { status.setText("ZIP đã lưu: " + zip.getAbsolutePath()); }
    }
}
