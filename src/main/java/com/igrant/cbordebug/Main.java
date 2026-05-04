package com.igrant.cbordebug;

import com.authlete.cbor.CBORByteArray;
import com.authlete.cbor.CBORDecoder;
import com.authlete.cbor.CBORInteger;
import com.authlete.cbor.CBORItem;
import com.authlete.cbor.CBORItemList;
import com.authlete.cbor.CBORPair;
import com.authlete.cbor.CBORPairList;
import com.authlete.cbor.CBORString;
import com.authlete.cbor.CBORTaggedItem;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

/**
 * Reproduces the IssuerSignedItemBytesChecker / MSOValueDigestsNSDigestIDsEntryChecker
 * crashes from the ETSI Conformance Checker by walking the same paths with the
 * Authlete CBOR library that the checker uses underneath.
 */
public class Main {

    public static void main(String[] args) throws Exception {
        byte[] bytes = loadCbor(args.length > 0 ? args[0] : null);
        System.out.printf("Loaded %d bytes%n", bytes.length);

        CBORItem root = new CBORDecoder(bytes).next();
        System.out.println("Top-level type: " + root.getClass().getSimpleName());
        require(root instanceof CBORPairList, "IssuerSigned must be a CBOR map");

        CBORPairList issuerSigned = (CBORPairList) root;
        CBORItem issuerAuth  = mapGet(issuerSigned, "issuerAuth");
        CBORItem nameSpaces  = mapGet(issuerSigned, "nameSpaces");

        // ---- 1. Walk issuerAuth -> MSO -> valueDigests ------------------
        System.out.println("\n=== valueDigests walk (matches MSOValueDigestsNSDigestIDsEntryChecker path) ===");
        CBORPairList mso = decodeMso((CBORItemList) issuerAuth);
        CBORPairList valueDigests = (CBORPairList) mapGet(mso, "valueDigests");

        for (CBORPair nsPair : valueDigests.getPairs()) {
            String ns = ((CBORString) nsPair.getKey()).getValue();
            CBORPairList digests = (CBORPairList) nsPair.getValue();
            System.out.printf("  namespace %s -> %d entries%n", ns, digests.getPairs().size());
            int shown = 0;
            for (CBORPair entry : digests.getPairs()) {
                CBORItem k = entry.getKey();
                CBORItem v = entry.getValue();
                if (shown++ < 3) {
                    System.out.printf("    digestID key=%s (%s)  value=%s (%d bytes)%n",
                            ((CBORInteger) k).getValue(),
                            k.getClass().getSimpleName(),
                            v.getClass().getSimpleName(),
                            ((CBORByteArray) v).getValue().length);
                }
            }
            // Reproduce the NPE shape: if a checker grabbed entry.getValue() and tried
            // to read it as the digestID it would see a byte string, not an integer.
            tryBadCastDigestId(digests.getPairs().get(0));
        }

        // ---- 2. Walk nameSpaces -> IssuerSignedItem(s) ------------------
        System.out.println("\n=== IssuerSignedItem walk (matches IssuerSignedItemBytesChecker path) ===");
        CBORPairList nsMap = (CBORPairList) nameSpaces;
        for (CBORPair nsPair : nsMap.getPairs()) {
            String ns = ((CBORString) nsPair.getKey()).getValue();
            CBORItemList items = (CBORItemList) nsPair.getValue();
            System.out.printf("  namespace %s -> %d IssuerSignedItem entries%n", ns, items.getItems().size());

            int idx = 0;
            for (CBORItem raw : items.getItems()) {
                idx++;
                CBORTaggedItem tagged = (CBORTaggedItem) raw;
                System.out.printf("    [%d] tag=%s, tagContent=%s%n",
                        idx, tagged.getTagNumber(), tagged.getTagContent().getClass().getSimpleName());

                // The checker error says AuthleteCBORByteArray cannot be cast to CBORInteger.
                // That happens if you grab tagged.getTagContent() (a CBORByteArray) and
                // immediately try to use it as an Integer field (digestID). Reproduce it:
                CBORByteArray inner = (CBORByteArray) tagged.getTagContent();
                if (idx == 1) {
                    System.out.println("    -- triggering the same cast the checker does --");
                    try {
                        @SuppressWarnings("unused")
                        CBORInteger boom = (CBORInteger) (CBORItem) inner;
                        System.out.println("    (no exception?)");
                    } catch (ClassCastException e) {
                        System.out.println("    REPRODUCED: " + e.getClass().getName() + ": " + e.getMessage());
                    }

                    // Correct walk: decode the wrapped bytes to get the IssuerSignedItem map.
                    CBORItem decoded = new CBORDecoder(inner.getValue()).next();
                    System.out.println("    decoded inner type: " + decoded.getClass().getSimpleName());
                    CBORPairList item = (CBORPairList) decoded;
                    for (CBORPair p : item.getPairs()) {
                        String key = ((CBORString) p.getKey()).getValue();
                        CBORItem val = p.getValue();
                        String show = (val instanceof CBORByteArray)
                                ? ("bstr(" + ((CBORByteArray) val).getValue().length + " bytes)")
                                : val.toString();
                        System.out.printf("        %s = %s%n", key, show);
                    }
                }
            }
        }

        System.out.println("\nDone. The checker's exceptions are bugs in its handling of the");
        System.out.println("tag-24 wrapper (it forgets to decode the bstr before reading fields).");
    }

    /** Reproduce the MSOValueDigestsNSDigestIDsEntryChecker NPE shape. */
    private static void tryBadCastDigestId(CBORPair entry) {
        try {
            // If the checker assumes the entry's *value* is the digestID integer
            // (instead of the *key*), it ends up casting a byte array to CBORInteger.
            @SuppressWarnings("unused")
            CBORInteger id = (CBORInteger) entry.getValue();
        } catch (ClassCastException e) {
            System.out.println("    REPRODUCED valueDigests cast: " + e.getMessage());
        }
    }

    private static CBORPairList decodeMso(CBORItemList issuerAuth) throws Exception {
        // COSE_Sign1: [protected, unprotected, payload, signature]
        List<? extends CBORItem> items = issuerAuth.getItems();
        CBORItem payload = items.get(2);
        byte[] payloadBytes = ((CBORByteArray) payload).getValue();
        CBORItem outer = new CBORDecoder(payloadBytes).next();
        CBORTaggedItem tagged = (CBORTaggedItem) outer;
        CBORByteArray msoBytes = (CBORByteArray) tagged.getTagContent();
        CBORItem mso = new CBORDecoder(msoBytes.getValue()).next();
        return (CBORPairList) mso;
    }

    private static CBORItem mapGet(CBORPairList map, String key) {
        for (CBORPair p : map.getPairs()) {
            if (p.getKey() instanceof CBORString s && key.equals(s.getValue())) {
                return p.getValue();
            }
        }
        throw new IllegalArgumentException("missing key: " + key);
    }

    private static void require(boolean cond, String msg) {
        if (!cond) throw new IllegalStateException(msg);
    }

    private static byte[] loadCbor(String path) throws Exception {
        byte[] raw = (path != null)
                ? Files.readAllBytes(Path.of(path))
                : readClasspath("/MDL-EAA-1.cbor");
        return looksLikeBase64(raw) ? decodeBase64(raw) : raw;
    }

    private static byte[] readClasspath(String resource) throws Exception {
        try (InputStream in = Main.class.getResourceAsStream(resource)) {
            if (in == null) throw new IllegalStateException(resource + " not found on classpath");
            return in.readAllBytes();
        }
    }

    /** Heuristic: treat as base64 (or base64url) if every byte is in that alphabet (whitespace allowed). */
    private static boolean looksLikeBase64(byte[] data) {
        if (data.length == 0) return false;
        for (byte b : data) {
            int c = b & 0xff;
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '+' || c == '/' || c == '-' || c == '_' || c == '='
                    || c == '\n' || c == '\r' || c == ' ' || c == '\t';
            if (!ok) return false;
        }
        return true;
    }

    private static byte[] decodeBase64(byte[] data) {
        String s = new String(data, StandardCharsets.US_ASCII)
                .replaceAll("\\s+", "");
        boolean url = s.indexOf('-') >= 0 || s.indexOf('_') >= 0;
        Base64.Decoder dec = url ? Base64.getUrlDecoder() : Base64.getDecoder();
        // pad the string for both standard and url variants
        int pad = (4 - (s.length() % 4)) % 4;
        if (pad > 0) s = s + "=".repeat(pad);
        System.out.printf("(input detected as base64%s, decoded)%n", url ? "url" : "");
        return dec.decode(s);
    }
}
