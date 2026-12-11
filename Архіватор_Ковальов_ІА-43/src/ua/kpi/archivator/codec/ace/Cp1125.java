package ua.kpi.archivator.codec.ace;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;

final class Cp1125 extends Charset {
    private static final char[] HIGH = ("\u0410\u0411\u0412\u0413\u0414\u0415\u0416\u0417\u0418\u0419\u041a\u041b\u041c\u041d\u041e\u041f\u0420\u0421\u0422\u0423\u0424\u0425\u0426\u0427\u0428\u0429\u042a\u042b\u042c\u042d\u042e\u042f"
            + "\u0430\u0431\u0432\u0433\u0434\u0435\u0436\u0437\u0438\u0439\u043a\u043b\u043c\u043d\u043e\u043f\u2591\u2592\u2593\u2502\u2524\u2561\u2562\u2556\u2555\u2563\u2551\u2557\u255d\u255c\u255b\u2510"
            + "\u2514\u2534\u252c\u251c\u2500\u253c\u255e\u255f\u255a\u2554\u2569\u2566\u2560\u2550\u256c\u2567\u2568\u2564\u2565\u2559\u2558\u2552\u2553\u256b\u256a\u2518\u250c\u2588\u2584\u258c\u2590\u2580"
            + "\u0440\u0441\u0442\u0443\u0444\u0445\u0446\u0447\u0448\u0449\u044a\u044b\u044c\u044d\u044e\u044f\u0401\u0451\u0490\u0491\u0404\u0454\u0406\u0456\u0407\u0457\u00b7\u221a\u2116\u00a4\u25a0\u00a0").toCharArray();

    Cp1125() { super("x-IBM1125", new String[]{"cp1125"}); }
    @Override public boolean contains(Charset other) { return other.name().equalsIgnoreCase("US-ASCII") || other instanceof Cp1125; }
    @Override public CharsetDecoder newDecoder() {
        return new CharsetDecoder(this, 1, 1) {
            @Override protected CoderResult decodeLoop(ByteBuffer input, CharBuffer output) {
                while (input.hasRemaining()) {
                    if (!output.hasRemaining()) return CoderResult.OVERFLOW;
                    int value = input.get() & 255;
                    output.put(value < 128 ? (char)value : HIGH[value-128]);
                }
                return CoderResult.UNDERFLOW;
            }
        };
    }
    @Override public CharsetEncoder newEncoder() {
        return new CharsetEncoder(this, 1, 1) {
            @Override protected CoderResult encodeLoop(CharBuffer input, ByteBuffer output) {
                while (input.hasRemaining()) {
                    if (!output.hasRemaining()) return CoderResult.OVERFLOW;
                    char value = input.get(input.position());
                    int encoded = value < 128 ? value : -1;
                    if (encoded < 0) for (int i=0;i<HIGH.length;i++) if (HIGH[i]==value) {encoded=i+128;break;}
                    if (encoded < 0) return CoderResult.unmappableForLength(1);
                    input.get(); output.put((byte)encoded);
                }
                return CoderResult.UNDERFLOW;
            }
        };
    }
}
