package campus.air;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

final class Photo {
    private static final int EDGE = 768;

    private Photo() {}

    static Intent pick() {
        return new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*")
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
    }

    private static AtomicFile file(Context c) {
        return new AtomicFile(new File(c.getNoBackupFilesDir(), "photo.png"));
    }

    static synchronized Bitmap load(Context c) {
        try (InputStream in = file(c).openRead()) {
            return BitmapFactory.decodeStream(in);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static synchronized void clear(Context c) {
        file(c).delete();
    }

    static Bitmap save(Context c, Uri uri) throws IOException {
        if (uri == null || !"content".equals(uri.getScheme())) {
            throw new IOException("无效的图片地址");
        }
        try {
            Bitmap thumb = thumbnail(c, uri);
            store(c, thumb);
            return thumb;
        } catch (RuntimeException e) {
            throw new IOException("无法读取或保存图片", e);
        }
    }

    private static InputStream open(Context c, Uri uri) throws IOException {
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("无法打开图片");
        return in;
    }

    private static Bitmap thumbnail(Context c, Uri uri) throws IOException {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        try (InputStream in = open(c, uri)) {
            BitmapFactory.decodeStream(in, null, opts);
        }
        int edge = Math.max(opts.outWidth, opts.outHeight);
        if (opts.outWidth <= 0 || opts.outHeight <= 0 || edge > 65535) {
            throw new IOException("图片格式或尺寸不受支持");
        }
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = 1;
        while (edge >= 2 * EDGE * opts.inSampleSize) opts.inSampleSize *= 2;
        Bitmap source;
        try (InputStream in = open(c, uri)) {
            source = BitmapFactory.decodeStream(in, null, opts);
        }
        if (source == null) throw new IOException("无法解码图片");

        int w = source.getWidth(), h = source.getHeight();
        float scale = Math.min(1f, (float) EDGE / Math.max(w, h));
        Matrix transform = new Matrix();
        transform.setScale(scale, scale);
        try (InputStream in = open(c, uri)) {
            ExifInterface exif = new ExifInterface(in);
            int orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
            switch (orientation) {
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: transform.postScale(-1, 1); break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL: transform.postScale(1, -1); break;
                case ExifInterface.ORIENTATION_ROTATE_180: transform.postRotate(180); break;
                case ExifInterface.ORIENTATION_ROTATE_90: transform.postRotate(90); break;
                case ExifInterface.ORIENTATION_ROTATE_270: transform.postRotate(270); break;
                case ExifInterface.ORIENTATION_TRANSPOSE:
                    transform.postScale(-1, 1);
                    transform.postRotate(-90);
                    break;
                case ExifInterface.ORIENTATION_TRANSVERSE:
                    transform.postScale(-1, 1);
                    transform.postRotate(90);
                    break;
            }
        } catch (IOException ignored) {
            // Some decodable formats have no readable EXIF metadata.
        }
        Bitmap result = Bitmap.createBitmap(source, 0, 0, w, h, transform, true);
        if (source != result) source.recycle();
        return result;
    }

    private static synchronized void store(Context c, Bitmap thumb) throws IOException {
        AtomicFile target = file(c);
        FileOutputStream out = target.startWrite();
        try {
            if (!thumb.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw new IOException("缩略图写入失败");
            }
            target.finishWrite(out);
        } catch (IOException | RuntimeException e) {
            target.failWrite(out);
            throw e;
        }
    }
}
