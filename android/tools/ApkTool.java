// SPDX-License-Identifier: GPL-3.0-only
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Enumeration;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Помощник сборки (запускается как `java ApkTool.java …`, нужен только JDK):
 * добавляет classes.dex в APK от aapt2, не трогая остальные записи —
 * несжатые (resources.arsc) остаются несжатыми, как требует Android 11+.
 *
 *   java ApkTool.java add-dex base.apk classes.dex out.apk
 */
public final class ApkTool {
    public static void main(String[] args) throws IOException {
        if (args.length != 4 || !"add-dex".equals(args[0])) {
            System.err.println("usage: java ApkTool.java add-dex base.apk classes.dex out.apk");
            System.exit(2);
        }
        File base = new File(args[1]), dex = new File(args[2]), out = new File(args[3]);
        try (ZipFile in = new ZipFile(base);
             ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(out))) {
            Enumeration<? extends ZipEntry> it = in.entries();
            while (it.hasMoreElements()) {
                ZipEntry e = it.nextElement();
                if (e.getName().equals("classes.dex")) continue;
                byte[] data = read(in.getInputStream(e));
                ZipEntry n = new ZipEntry(e.getName());
                n.setTime(e.getTime());
                if (e.getMethod() == ZipEntry.STORED) {
                    stored(n, data);
                } else {
                    n.setMethod(ZipEntry.DEFLATED);
                }
                zos.putNextEntry(n);
                zos.write(data);
                zos.closeEntry();
            }
            ZipEntry d = new ZipEntry("classes.dex");
            d.setMethod(ZipEntry.DEFLATED);
            zos.putNextEntry(d);
            zos.write(Files.readAllBytes(dex.toPath()));
            zos.closeEntry();
        }
    }

    private static void stored(ZipEntry n, byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        n.setMethod(ZipEntry.STORED);
        n.setSize(data.length);
        n.setCompressedSize(data.length);
        n.setCrc(crc.getValue());
    }

    private static byte[] read(InputStream in) throws IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = s.read(b)) > 0) buf.write(b, 0, n);
            return buf.toByteArray();
        }
    }
}
