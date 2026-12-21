package vn.paper.scan;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.RequiresApi;
import androidx.core.content.FileProvider;

import com.google.mlkit.vision.documentscanner.GmsDocumentScanning;
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions;
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {
    private static final int SCAN_REQUEST = 4201;
    private static final int SAVE_REQUEST = 4202;
    private static final String TAG = "PaperScan";
    private static final String STATE_PDF = "pdfPath";

    private File pdfFile;
    private int pageCount;
    private boolean pendingSavePicker;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(0xfff7f7f3);
        getWindow().setNavigationBarColor(0xfff7f7f3);
        getWindow().getDecorView().setSystemUiVisibility(0x2000 | 0x10);
        if (state != null) {
            String pdf = state.getString(STATE_PDF);
            if (pdf != null) pdfFile = new File(pdf);
            pageCount = state.getInt("pageCount", 0);
            pendingSavePicker = state.getBoolean("pendingSavePicker", false);
            if (pendingSavePicker) return;
            if (isPdfAvailable()) { showPdfActions(); return; }
        }
        startScanner();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        if (pdfFile != null) out.putString(STATE_PDF, pdfFile.getAbsolutePath());
        out.putInt("pageCount", pageCount);
        out.putBoolean("pendingSavePicker", pendingSavePicker);
        super.onSaveInstanceState(out);
    }

    private void startScanner() {
        new AlertDialog.Builder(this).setTitle("Quét tài liệu")
                .setMessage("Trong màn hình quét, chuyển Auto Capture sang Off nếu muốn tự bấm nút chụp. Bộ quét vẫn sẽ căn mép và cắt trang.")
                .setPositiveButton("Mở bộ quét", (d, w) -> launchScanner())
                .setNegativeButton("Đóng", (d, w) -> finish()).show();
    }

    private void launchScanner() {
        GmsDocumentScannerOptions options = new GmsDocumentScannerOptions.Builder()
                .setGalleryImportAllowed(true)
                .setPageLimit(100)
                .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF,
                        GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                .build();
        GmsDocumentScanning.getClient(options).getStartScanIntent(this)
                .addOnSuccessListener(sender -> {
                    try { startIntentSenderForResult(sender, SCAN_REQUEST, null, 0, 0, 0); }
                    catch (Exception e) { Log.e(TAG, "Could not launch document scanner", e); showError("Không mở được bộ quét tài liệu."); }
                })
                .addOnFailureListener(e -> {
                    Log.e(TAG, "Could not initialize document scanner", e);
                    showError("Không khởi động được bộ quét. Hãy kiểm tra Google Play services rồi thử lại.");
                });
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == SCAN_REQUEST) {
            if (resultCode != RESULT_OK || data == null) {
                new AlertDialog.Builder(this).setTitle("Chưa quét xong")
                        .setMessage("Bạn có thể mở lại bộ quét và thử lần nữa.")
                        .setPositiveButton("Quét lại", (d, w) -> launchScanner())
                        .setNegativeButton("Đóng", (d, w) -> finish()).show();
                return;
            }
            GmsDocumentScanningResult result = GmsDocumentScanningResult.fromActivityResultIntent(data);
            if (result == null || result.getPdf() == null) { showError("Bộ quét không tạo được PDF."); return; }
            try {
                File folder = new File(getFilesDir(), "scans");
                if (!folder.exists() && !folder.mkdirs()) throw new Exception("Cannot create PDF folder");
                pdfFile = new File(folder, "Newscan-" + System.currentTimeMillis() + ".pdf");
                try (InputStream in = getContentResolver().openInputStream(result.getPdf().getUri());
                     OutputStream out = new FileOutputStream(pdfFile)) {
                    if (in == null) throw new Exception("Scanner PDF is unavailable");
                    copyPdf(in, out);
                }
                pageCount = result.getPdf().getPageCount();
                if (!isPdfAvailable()) throw new Exception("Scanner returned an empty PDF");
                showPdfActions();
            } catch (Exception e) {
                Log.e(TAG, "Could not preserve scanner PDF", e);
                if (pdfFile != null) pdfFile.delete();
                pdfFile = null;
                showError("Không đọc được PDF từ bộ quét. Hãy quét lại tài liệu.");
            }
            return;
        }
        if (requestCode == SAVE_REQUEST) {
            pendingSavePicker = false;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) writePdfTo(data.getData());
            else showPdfActions();
        }
    }

    private String fileName() {
        return pdfFile == null ? "Newscan.pdf" : pdfFile.getName();
    }

    private void showPdfActions() {
        new AlertDialog.Builder(this).setTitle("Đã tạo PDF")
                .setMessage(pageCount + " trang. Bạn có thể lưu vào Tải xuống hoặc chia sẻ file PDF.")
                .setPositiveButton("Lưu PDF", (d, w) -> savePdf())
                .setNeutralButton("Chia sẻ", (d, w) -> sharePdf())
                .setNegativeButton("Quét tiếp", (d, w) -> { pdfFile = null; pageCount = 0; launchScanner(); })
                .setOnCancelListener(d -> finish()).show();
    }

    private void savePdf() {
        if (!isPdfAvailable()) { showError("Không tìm thấy PDF để lưu."); return; }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveToDownloads(); else openSavePicker();
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private void saveToDownloads() {
        Uri destination = null;
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, fileName());
            values.put(MediaStore.Downloads.MIME_TYPE, "application/pdf");
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            destination = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (destination == null) throw new Exception("Cannot create Downloads entry");
            try (InputStream in = new FileInputStream(pdfFile); OutputStream out = getContentResolver().openOutputStream(destination, "w")) {
                if (out == null) throw new Exception("Cannot open Downloads file");
                copyPdf(in, out);
            }
            ContentValues ready = new ContentValues(); ready.put(MediaStore.Downloads.IS_PENDING, 0);
            if (getContentResolver().update(destination, ready, null, null) != 1) throw new Exception("Cannot finalize Downloads file");
            Toast.makeText(this, "Đã lưu vào Tải xuống: " + fileName(), Toast.LENGTH_LONG).show();
            showAfterSave();
        } catch (Exception e) {
            Log.e(TAG, "Saving to Downloads failed; opening location picker", e);
            if (destination != null) getContentResolver().delete(destination, null, null);
            openSavePicker();
        }
    }

    private void openSavePicker() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf");
        intent.putExtra(Intent.EXTRA_TITLE, fileName());
        pendingSavePicker = true;
        try { startActivityForResult(intent, SAVE_REQUEST); }
        catch (Exception e) { pendingSavePicker = false; Log.e(TAG, "Save picker failed", e); showSaveError(); }
    }

    private void writePdfTo(Uri target) {
        try (InputStream in = new FileInputStream(pdfFile); OutputStream out = getContentResolver().openOutputStream(target, "w")) {
            if (out == null) throw new Exception("Cannot open selected file");
            copyPdf(in, out);
            Toast.makeText(this, "Đã lưu PDF vào vị trí bạn chọn", Toast.LENGTH_LONG).show();
            showAfterSave();
        } catch (Exception e) { Log.e(TAG, "Saving to selected location failed", e); showSaveError(); }
    }

    private long copyPdf(InputStream in, OutputStream out) throws Exception {
        byte[] buffer = new byte[16384]; int n; long total = 0;
        while ((n = in.read(buffer)) != -1) { out.write(buffer, 0, n); total += n; }
        out.flush();
        if (total < 5) throw new Exception("PDF is empty");
        return total;
    }

    private void sharePdf() {
        if (!isPdfAvailable()) { showError("Không tìm thấy PDF để chia sẻ."); return; }
        Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", pdfFile);
        Intent send = new Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri);
        send.setClipData(ClipData.newUri(getContentResolver(), "PDF tài liệu", uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(Intent.createChooser(send, "Chia sẻ PDF")); }
        catch (Exception e) { Log.e(TAG, "Sharing PDF failed", e); showError("Không mở được ứng dụng chia sẻ."); }
    }

    private boolean isPdfAvailable() { return pdfFile != null && pdfFile.isFile() && pdfFile.length() > 0; }

    private void showSaveError() {
        new AlertDialog.Builder(this).setTitle("Chưa lưu được PDF")
                .setMessage("File PDF vẫn nằm trong ứng dụng. Hãy thử chọn vị trí khác hoặc chia sẻ.")
                .setPositiveButton("Chọn nơi lưu", (d, w) -> openSavePicker())
                .setNeutralButton("Chia sẻ", (d, w) -> sharePdf()).setNegativeButton("Đóng", null).show();
    }

    private void showAfterSave() {
        new AlertDialog.Builder(this).setTitle("PDF đã lưu")
                .setItems(new String[]{"Chia sẻ PDF", "Quét tài liệu khác", "Đóng"}, (d, which) -> {
                    if (which == 0) sharePdf();
                    else if (which == 1) { pdfFile = null; pageCount = 0; launchScanner(); }
                    else finish();
                }).show();
    }

    private void showError(String message) {
        new AlertDialog.Builder(this).setTitle("Paper Scan").setMessage(message)
                .setPositiveButton("Thử lại", (d, w) -> { if (isPdfAvailable()) showPdfActions(); else launchScanner(); })
                .setNegativeButton("Đóng", (d, w) -> finish()).show();
    }
}
