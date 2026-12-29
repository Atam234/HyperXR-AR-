package com.hypermagic.clear;

import android.view.Surface;

// Runs in a process of Shizuku, which the user starts and allows.
interface IShell {
    void destroy() = 16777114;
    // Opens the app (package/activity) on a new screen drawn into [to]; the number of the screen, or -1.
    int open(in Surface to, int w, int h, int dpi, String component) = 1;
    String error() = 2;
    // null: the screen is off and its app rests.
    void draw(int screen, in Surface to) = 3;
    void touch(int screen, int action, float x, float y, long down, long at) = 4;
    void key(int screen, int code) = 5;
    void text(int screen, String text) = 6;
    void close(int screen) = 7;
}
