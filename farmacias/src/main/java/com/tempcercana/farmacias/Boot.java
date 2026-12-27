package com.tempcercana.farmacias;

/** Arranque del móvil (incluido el "encendido rápido" de algunos fabricantes) o app actualizada. */
final class Boot {
    private Boot() {}

    static boolean is(String a) {
        return "android.intent.action.BOOT_COMPLETED".equals(a)
                || "android.intent.action.QUICKBOOT_POWERON".equals(a)
                || "com.htc.intent.action.QUICKBOOT_POWERON".equals(a)
                || "android.intent.action.MY_PACKAGE_REPLACED".equals(a);
    }
}
