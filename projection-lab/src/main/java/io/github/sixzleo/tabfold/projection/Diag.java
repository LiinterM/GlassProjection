package io.github.sixzleo.tabfold.projection;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 临时诊断：把关键状态写到 Download/DSH-Go/glass-log.txt */
final class Diag {
    static void log(String msg) {
        try {
            File f = new File("/sdcard/Download/DSH-Go/glass-log.txt");
            if (f.length() > 300000) f.delete();
            FileWriter w = new FileWriter(f, true);
            w.write(new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date()) + " " + msg + "\n");
            w.close();
        } catch (Exception ignored) { }
    }
}
