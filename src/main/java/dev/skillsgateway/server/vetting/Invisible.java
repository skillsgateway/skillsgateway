package dev.skillsgateway.server.vetting;

import io.github.reqstool.annotations.Requirements;

/** Characters a reader of rendered text does not see: format characters and default-ignorables. */
public final class Invisible {

    /** Unicode's Default_Ignorable_Code_Point ranges, which the JDK's patterns do not name. */
    private static final int[][] IGNORABLE = {
        {0x00AD, 0x00AD}, {0x034F, 0x034F}, {0x061C, 0x061C}, {0x115F, 0x1160}, {0x17B4, 0x17B5},
        {0x180B, 0x180F}, {0x200B, 0x200F}, {0x202A, 0x202E}, {0x2060, 0x206F}, {0x3164, 0x3164},
        {0xFE00, 0xFE0F}, {0xFEFF, 0xFEFF}, {0xFFA0, 0xFFA0}, {0xFFF0, 0xFFF8}, {0x1BCA0, 0x1BCA3},
        {0x1D173, 0x1D17A}, {0xE0000, 0xE0FFF}
    };

    private Invisible() {}

    @Requirements({"GW_VETTING_0083"})
    public static boolean is(int codePoint) {
        if (Character.getType(codePoint) == Character.FORMAT) {
            return true;
        }
        for (int[] range : IGNORABLE) {
            if (codePoint >= range[0] && codePoint <= range[1]) {
                return true;
            }
        }
        return false;
    }
}
