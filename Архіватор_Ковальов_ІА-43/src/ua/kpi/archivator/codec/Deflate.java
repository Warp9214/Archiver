package ua.kpi.archivator.codec;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

public final class Deflate {
    private static final int WINDOW_SIZE = 32768;
    private static final int[] LENGTH_BASE = {3,4,5,6,7,8,9,10,11,13,15,17,19,23,27,31,35,43,51,59,67,83,99,115,131,163,195,227,258};
    private static final int[] LENGTH_BITS = {0,0,0,0,0,0,0,0,1,1,1,1,2,2,2,2,3,3,3,3,4,4,4,4,5,5,5,5,0};
    private static final int[] DISTANCE_BASE = {1,2,3,4,5,7,9,13,17,25,33,49,65,97,129,193,257,385,513,769,1025,1537,2049,3073,4097,6145,8193,12289,16385,24577};
    private static final int[] DISTANCE_BITS = {0,0,0,0,1,1,2,2,3,3,4,4,5,5,6,6,7,7,8,8,9,9,10,10,11,11,12,12,13,13};
    private static final int[] CODE_LENGTH_ORDER = {16,17,18,0,8,7,9,6,10,5,11,4,12,3,13,2,14,1,15};
    private static final int[] FIXED_LENGTHS = new int[288];
    private static final Huffman FIXED_LITERALS;
    private static final Huffman FIXED_DISTANCES;
    static {
        Arrays.fill(FIXED_LENGTHS, 0, 144, 8);
        Arrays.fill(FIXED_LENGTHS, 144, 256, 9);
        Arrays.fill(FIXED_LENGTHS, 256, 280, 7);
        Arrays.fill(FIXED_LENGTHS, 280, 288, 8);
        int[] distances = new int[32]; Arrays.fill(distances, 5);
        try {
            FIXED_LITERALS = new Huffman(FIXED_LENGTHS);
            FIXED_DISTANCES = new Huffman(distances);
        } catch (IOException impossible) { throw new ExceptionInInitializerError(impossible); }
    }
    private Deflate() { }

    public static void compress(InputStream input, OutputStream output, ArchiveCodec.CompressionStrategy strategy) throws IOException {
        BitOutput bits = new BitOutput(output);
        boolean keepHistory = strategy == ArchiveCodec.CompressionStrategy.MAXIMUM;
        byte[] history = new byte[0];
        byte[] block = input.readNBytes(65535);
        do {
            byte[] next = input.readNBytes(65535);
            boolean last = next.length == 0;
            byte[] data = block;
            if (history.length != 0) {
                data = Arrays.copyOf(history, history.length + block.length);
                System.arraycopy(block, 0, data, history.length, block.length);
            }
            Tokens tokens = match(data, history.length, strategy.searchDepth());
            long fixedSize = 3 + 7;
            for (int i = 0; i < tokens.count; i++) {
                int length = tokens.length[i], value = tokens.value[i];
                if (length == 0) fixedSize += FIXED_LENGTHS[value];
                else {
                    int l = slot(length, LENGTH_BASE), d = slot(value, DISTANCE_BASE);
                    fixedSize += FIXED_LENGTHS[257+l] + LENGTH_BITS[l] + 5 + DISTANCE_BITS[d];
                }
            }
            bits.put(last ? 1 : 0, 1);
            if (fixedSize >= 8L * block.length + 35 && block.length > 0) {
                bits.put(0, 2); bits.align();
                bits.put(block.length, 16); bits.put(block.length ^ 65535, 16);
                for (byte value : block) bits.put(value & 255, 8);
            } else {
                bits.put(1, 2);
                for (int i = 0; i < tokens.count; i++) {
                    int length = tokens.length[i], value = tokens.value[i];
                    if (length == 0) FIXED_LITERALS.write(bits, value);
                    else {
                        int l = slot(length, LENGTH_BASE), d = slot(value, DISTANCE_BASE);
                        FIXED_LITERALS.write(bits, 257+l);
                        bits.put(length-LENGTH_BASE[l], LENGTH_BITS[l]);
                        FIXED_DISTANCES.write(bits, d);
                        bits.put(value-DISTANCE_BASE[d], DISTANCE_BITS[d]);
                    }
                }
                FIXED_LITERALS.write(bits, 256);
            }
            if (last) break;
            if (keepHistory) history = Arrays.copyOfRange(block, Math.max(0, block.length - WINDOW_SIZE), block.length);
            block = next;
        } while (true);
        bits.align();
    }

    private static Tokens match(byte[] data, int start, int depth) {
        Tokens tokens = new Tokens(data.length - start);
        int[] head = new int[65536], previous = new int[data.length];
        Arrays.fill(head, -1); Arrays.fill(previous, -1);
        for (int pos = 0; pos < start; pos++) remember(data, pos, head, previous);
        for (int pos = start; pos < data.length;) {
            int best = 0, distance = 0, hash = hash(data, pos);
            if (hash >= 0) {
                int limit = Math.min(258, data.length-pos), candidate = head[hash];
                for (int tried = 0; candidate >= 0 && pos-candidate <= WINDOW_SIZE && tried < depth;
                     candidate = previous[candidate], tried++) {
                    int length = 0;
                    while (length < limit && data[candidate+length] == data[pos+length]) length++;
                    if (length > best) { best = length; distance = pos-candidate; }
                    if (best == limit) break;
                }
            }
            int consumed = best >= 3 ? best : 1;
            tokens.length[tokens.count] = best >= 3 ? best : 0;
            tokens.value[tokens.count++] = best >= 3 ? distance : data[pos] & 255;
            for (int end = pos+consumed; pos < end; pos++) remember(data, pos, head, previous);
        }
        return tokens;
    }
    private static void remember(byte[] data, int pos, int[] head, int[] previous) {
        int hash = hash(data, pos);
        if (hash >= 0) {
            previous[pos] = head[hash];
            head[hash] = pos;
        }
    }
    private static int hash(byte[] data, int pos) {
        return pos+2 >= data.length ? -1 : (((data[pos]&255)*251+(data[pos+1]&255))*251+(data[pos+2]&255))&65535;
    }
    private static int slot(int value, int[] bases) {
        int slot = 0;
        while (slot+1 < bases.length && value >= bases[slot+1]) slot++;
        return slot;
    }
    private static final class Tokens {
        final int[] length, value;
        int count;
        Tokens(int size) { length = new int[size]; value = new int[size]; }
    }

    public static long expand(InputStream input, OutputStream output, long limit) throws IOException {
        BitInput bits = new BitInput(input);
        Window window = new Window(output, limit);
        boolean last;
        do {
            last = bits.get(1) != 0;
            int type = bits.get(2);
            if (type == 0) {
                bits.align();
                int length = bits.get(16), complement = bits.get(16);
                if ((length ^ complement) != 65535) throw corrupt();
                for (int n = 0; n < length; n++) window.put(bits.get(8));
            } else if (type == 1 || type == 2) {
                Huffman literals = FIXED_LITERALS, distances = FIXED_DISTANCES;
                if (type == 2) {
                    int literalCount = bits.get(5)+257, distanceCount = bits.get(5)+1, codeCount = bits.get(4)+4;
                    if (literalCount > 286) throw corrupt();
                    int[] lengths = new int[19];
                    for (int n = 0; n < codeCount; n++) lengths[CODE_LENGTH_ORDER[n]] = bits.get(3);
                    Huffman codes = new Huffman(lengths);
                    int[] all = new int[literalCount+distanceCount];
                    for (int pos = 0; pos < all.length;) {
                        int value = codes.read(bits);
                        if (value < 16) all[pos++] = value;
                        else {
                            if (value == 16 && pos == 0) throw corrupt();
                            int count = value == 16 ? 3+bits.get(2) : value == 17 ? 3+bits.get(3) : 11+bits.get(7);
                            int repeated = value == 16 ? all[pos-1] : 0;
                            if (pos+count > all.length) throw corrupt();
                            Arrays.fill(all, pos, pos+count, repeated); pos += count;
                        }
                    }
                    if (all[256] == 0) throw corrupt();
                    literals = new Huffman(Arrays.copyOf(all, literalCount));
                    distances = new Huffman(Arrays.copyOfRange(all, literalCount, all.length));
                }
                for (;;) {
                    int value = literals.read(bits);
                    if (value < 256) window.put(value);
                    else if (value == 256) break;
                    else {
                        int l = value-257;
                        if (l >= LENGTH_BASE.length) throw corrupt();
                        int length = LENGTH_BASE[l]+bits.get(LENGTH_BITS[l]);
                        int d = distances.read(bits);
                        if (d >= DISTANCE_BASE.length) throw corrupt();
                        window.copy(DISTANCE_BASE[d]+bits.get(DISTANCE_BITS[d]), length);
                    }
                }
            } else throw corrupt();
        } while (!last);
        bits.align();
        return window.count;
    }

    private static final class Window {
        final byte[] data = new byte[32768];
        final OutputStream output;
        final long limit;
        long count;
        Window(OutputStream output, long limit) { this.output = output; this.limit = limit; }
        void put(int value) throws IOException {
            if (count >= limit) throw new IOException("Розмір розпакованих даних перевищує оголошений.");
            data[(int)(count++ & 32767)] = (byte)value;
            output.write(value);
        }
        void copy(int distance, int length) throws IOException {
            if (distance < 1 || distance > Math.min(count,32768)) throw corrupt();
            for (int n = 0; n < length; n++) put(data[(int)((count-distance)&32767)]&255);
        }
    }
    public interface BitSource { int get(int width) throws IOException; }
    static final class BitInput implements BitSource {
        final InputStream input;
        int value, remaining;
        BitInput(InputStream input) { this.input = input; }
        public int get(int width) throws IOException {
            int result = 0;
            for (int n = 0; n < width; n++) {
                if (remaining == 0) {
                    value = input.read(); remaining = 8;
                    if (value < 0) throw new EOFException("Обрізаний потік DEFLATE.");
                }
                result |= (value&1) << n; value >>>= 1; remaining--;
            }
            return result;
        }
        void align() { remaining = 0; }
    }
    static final class BitOutput {
        final OutputStream output;
        int value, used;
        BitOutput(OutputStream output) { this.output = output; }
        void put(int number, int width) throws IOException {
            for (int n = 0; n < width; n++) {
                value |= ((number >>> n)&1) << used;
                if (++used == 8) { output.write(value); used = 0; value = 0; }
            }
        }
        void align() throws IOException { if (used > 0) { output.write(value); used = 0; value = 0; } }
    }
    public static final class Huffman {
        final int[] lengths, codes, count = new int[16], first = new int[16], offset = new int[16], symbols;
        public Huffman(int[] lengths) throws IOException {
            this.lengths = lengths.clone(); codes = new int[lengths.length]; symbols = new int[lengths.length];
            for (int value : lengths) { if (value < 0 || value > 15) throw corrupt(); if (value > 0) count[value]++; }
            int code = 0, index = 0;
            for (int width = 1; width <= 15; width++) {
                code = (code+count[width-1]) << 1; first[width] = code; offset[width] = index;
                if (code+count[width] > (1 << width)) throw corrupt();
                for (int symbol = 0, next = code; symbol < lengths.length; symbol++) if (lengths[symbol] == width) {
                    codes[symbol] = next++; symbols[index++] = symbol;
                }
            }
        }
        public int read(BitSource bits) throws IOException {
            int code = 0;
            for (int width = 1; width <= 15; width++) {
                code = (code << 1) | bits.get(1);
                int index = code-first[width];
                if (index >= 0 && index < count[width]) return symbols[offset[width]+index];
            }
            throw corrupt();
        }
        void write(BitOutput bits, int symbol) throws IOException {
            int width = lengths[symbol];
            if (width == 0) throw corrupt();
            bits.put(Integer.reverse(codes[symbol]) >>> (32-width), width);
        }
    }
    private static IOException corrupt() { return new IOException("Пошкоджений потік DEFLATE або таблиця Гаффмана."); }
}
