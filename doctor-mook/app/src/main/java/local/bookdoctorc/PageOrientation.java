package local.bookdoctorc;

import android.content.pm.ActivityInfo;

/** A rotated phone still has the same smallest width. Windowed tasks belong to the system. */
final class PageOrientation {
    private PageOrientation() {}

    static int request(int smallestWidthDp, boolean multiWindow) {
        return !multiWindow && smallestWidthDp > 0 && smallestWidthDp < 600
                ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    }

    static boolean returnWide(int pageRequest, boolean landscapeAtEntry) {
        return pageRequest != ActivityInfo.SCREEN_ORIENTATION_PORTRAIT && landscapeAtEntry;
    }
}
