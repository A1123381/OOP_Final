package com.exambattle.common.protocol.payload;

/** GUEST_LOGIN（v0.11，D-046）：只有手機網頁可用，以暱稱當訪客登入。 */
public record GuestLoginRequest(String nickname) {
}
