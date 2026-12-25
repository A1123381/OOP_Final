package com.exambattle.client.gui.model;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.util.Map;

/**
 * 把手機加入網址編成 QR Code 的黑白方格（D-046）。不依賴 JavaFX，方便測試；畫面由 QrCodeView 繪製。
 */
public final class QrMatrix {

    /** 四周保留的空白格數（QR Code 規格建議至少 4 格，投影時 2 格已足夠辨識）。 */
    private static final int QUIET_ZONE = 2;

    private QrMatrix() {
    }

    /**
     * 編碼成方格：{@code result[y][x]} 為 true 表示黑色。包含四周的空白。
     *
     * @throws IllegalArgumentException 內容是空的或太長，無法編碼
     */
    public static boolean[][] encode(String text) {
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("QR Code 內容不可為空");
        }
        BitMatrix bits;
        try {
            bits = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, Map.of(
                    EncodeHintType.MARGIN, QUIET_ZONE,
                    EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M,
                    EncodeHintType.CHARACTER_SET, "UTF-8"));
        } catch (WriterException e) {
            throw new IllegalArgumentException("無法產生 QR Code：" + e.getMessage(), e);
        }
        boolean[][] cells = new boolean[bits.getHeight()][bits.getWidth()];
        for (int y = 0; y < bits.getHeight(); y++) {
            for (int x = 0; x < bits.getWidth(); x++) {
                cells[y][x] = bits.get(x, y);
            }
        }
        return cells;
    }
}
