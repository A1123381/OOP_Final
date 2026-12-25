package com.exambattle.client.gui.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 手機加入網址的 QR Code（D-046）。 */
class QrMatrixTest {

    @Test
    void encodesJoinUrlAsSquareWithQuietZoneAndFinderPattern() {
        boolean[][] cells = QrMatrix.encode("http://192.168.1.20:8080/join/K7M2XQ");
        int n = cells.length;
        for (boolean[] row : cells) {
            assertEquals(n, row.length, "QR Code 是正方形");
        }
        // 去掉兩側各 2 格空白後，邊長是 4 × 版本 + 17
        assertEquals(0, (n - 4 - 17) % 4);
        assertFalse(cells[0][0], "四周是空白");
        assertFalse(cells[1][n - 1]);
        // 左上、右上、左下的定位圖形外框是黑色
        assertTrue(cells[2][2]);
        assertTrue(cells[2][n - 3]);
        assertTrue(cells[n - 3][2]);
        assertFalse(cells[3][3], "定位圖形外框內有一圈白色");
    }

    @Test
    void rejectsEmptyContent() {
        assertThrows(IllegalArgumentException.class, () -> QrMatrix.encode(""));
        assertThrows(IllegalArgumentException.class, () -> QrMatrix.encode(null));
    }
}
