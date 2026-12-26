package app.flimmer.tv;

/**
 * Ergänzt das Player-Skript von YouTube, das die Bibliothek (NewPipe Extractor 0.27.2) zusammenstellt.
 *
 * Musikvideos und offizielle Videos kommen nur mit verschlüsselter Signatur („signatureCipher“).
 * Die Bibliothek findet die passende Funktion im aktuellen Skript nicht mehr und lässt solche
 * Formate still weg. Dieselbe Funktion, die den n-Parameter liefert, entschlüsselt aber auch die
 * Signatur, wenn man sie ihr als drittes Argument gibt. Werte, die mit {@link #SIG} beginnen,
 * werden deshalb als Signatur behandelt, alle anderen wie bisher als n-Parameter.
 */
final class PlayerJs {

    static final String SIG = "SIG~";
    private static final String CALL = "(\"https://www.youtube.com/\", \"s\", undefined)";

    private PlayerJs() {
    }

    static String patch(String code, String functionName) {
        if (!"deobfuscate_n_param".equals(functionName)) return code;
        String head = "function deobfuscate_n_param(n){";
        int k = code.lastIndexOf(head);
        if (k < 0) return code;
        String tail = code.substring(k + head.length());
        int a = tail.indexOf("const url = ");
        int b = tail.indexOf(CALL);
        if (a < 0 || b < a) return code;
        // Die Bibliothek ruft „name=function(){...};(...)“ auf – durch das Semikolon wird die
        // Funktion nie ausgeführt. In Klammern setzen, damit sie wirklich läuft.
        String fn = tail.substring(a + "const url = ".length(), b).trim();
        while (fn.endsWith(";")) fn = fn.substring(0, fn.length() - 1);
        return code.substring(0, k)
                + "var __mtUrl = (" + fn + ");\n"
                + head + "\n"
                + "if (n.indexOf(\"" + SIG + "\") === 0) {\n"
                + "  const v = __mtUrl(\"https://www.youtube.com/\", \"s\", encodeURIComponent(n.substring("
                + SIG.length() + "))).get(\"s\");\n"
                + "  if (!v) throw new Error(\"keine Signatur\");\n"
                + "  return decodeURIComponent(v);\n"
                + "}\n"
                + tail.substring(0, a) + "const url = __mtUrl" + tail.substring(b);
    }
}
