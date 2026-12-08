package com.chessnow.app;

/**
 * Shizuku user service for FLAG_SECURE frames.
 * Frame is returned in chunks so it fits binder limits.
 */
interface ISecureShot {
    void destroy() = 16777114;

    /** Encoded frame size in bytes, or negative on failure. */
    int capture(int width, int height) = 2;

    /** Slice of the last capture(). */
    byte[] chunk(int offset, int length) = 3;

    /** Why the last capture() failed. */
    String lastError() = 4;
}
