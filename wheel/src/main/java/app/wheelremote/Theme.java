package app.wheelremote;

/** Colour sets for the player body, the wheel and the little screen. */
final class Theme {
    final String name;
    final int body;
    final boolean lightBody;      // dark system-bar icons on a light body
    final int wheel, wheelEdge, wheelLabel, wheelPressed;
    final int center, centerEdge;
    final int bezel;
    final int lcdTop, lcdBottom, text, subText;
    final int statusTop, statusBottom, statusText;
    final int hlTop, hlBottom, hlText;
    final int barFill, barTrack;

    private Theme(String name, int body, boolean lightBody,
                  int wheel, int wheelEdge, int wheelLabel, int wheelPressed,
                  int center, int centerEdge, int bezel,
                  int lcdTop, int lcdBottom, int text, int subText,
                  int statusTop, int statusBottom, int statusText,
                  int hlTop, int hlBottom, int hlText,
                  int barFill, int barTrack) {
        this.name = name;
        this.body = body;
        this.lightBody = lightBody;
        this.wheel = wheel;
        this.wheelEdge = wheelEdge;
        this.wheelLabel = wheelLabel;
        this.wheelPressed = wheelPressed;
        this.center = center;
        this.centerEdge = centerEdge;
        this.bezel = bezel;
        this.lcdTop = lcdTop;
        this.lcdBottom = lcdBottom;
        this.text = text;
        this.subText = subText;
        this.statusTop = statusTop;
        this.statusBottom = statusBottom;
        this.statusText = statusText;
        this.hlTop = hlTop;
        this.hlBottom = hlBottom;
        this.hlText = hlText;
        this.barFill = barFill;
        this.barTrack = barTrack;
    }

    // Shared light LCD used by most body colours.
    private static Theme lightLcd(String name, int body, boolean lightBody,
                                  int wheel, int wheelEdge, int wheelLabel, int wheelPressed,
                                  int center, int centerEdge) {
        return new Theme(name, body, lightBody, wheel, wheelEdge, wheelLabel, wheelPressed,
                center, centerEdge, 0xFF1E1E1E,
                0xFFFFFFFF, 0xFFEEF1F4, 0xFF111111, 0xFF6B6F74,
                0xFFF7F7F7, 0xFFCFD3D7, 0xFF1E1E1E,
                0xFF72B6F5, 0xFF2A7AD6, 0xFFFFFFFF,
                0xFF3A8DE0, 0xFFD5DAE0);
    }

    static final Theme[] ALL = {
            lightLcd("Classic White", 0xFFF3F3F1, true,
                    0xFFDCDCD9, 0xFFC4C4C0, 0xFF9C9C98, 0x22000000,
                    0xFFFBFBF9, 0xFFCDCDC9),
            lightLcd("Black", 0xFF1C1C1E, false,
                    0xFF2E2E30, 0xFF424245, 0xFFE8E8E8, 0x33FFFFFF,
                    0xFF1F1F21, 0xFF3C3C3F),
            lightLcd("Silver", 0xFFC8CACD, true,
                    0xFFF4F4F4, 0xFFD8D8D8, 0xFF8E8E8E, 0x22000000,
                    0xFFC8CACD, 0xFFB0B2B5),
            lightLcd("Red", 0xFFB3121E, false,
                    0xFFF4F4F4, 0xFFD8D8D8, 0xFF9A9A9A, 0x22000000,
                    0xFFB3121E, 0xFF8E0E18),
            lightLcd("Blue", 0xFF2D6FB8, false,
                    0xFFF4F4F4, 0xFFD8D8D8, 0xFF9A9A9A, 0x22000000,
                    0xFF2D6FB8, 0xFF245A96),
            new Theme("Midnight", 0xFF0F1318, false,
                    0xFF222830, 0xFF323A44, 0xFFC9D1DA, 0x33FFFFFF,
                    0xFF0F1318, 0xFF323A44, 0xFF000000,
                    0xFF151A20, 0xFF0B0E12, 0xFFEDEFF2, 0xFF8C96A2,
                    0xFF2B323B, 0xFF1A1F26, 0xFFDDE2E8,
                    0xFF4A8CE6, 0xFF2161BE, 0xFFFFFFFF,
                    0xFF4DA3FF, 0xFF2A313A),
    };

    static Theme get(int index) {
        if (index < 0 || index >= ALL.length) index = 0;
        return ALL[index];
    }
}
