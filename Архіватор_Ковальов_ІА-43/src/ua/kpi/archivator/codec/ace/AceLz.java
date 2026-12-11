package ua.kpi.archivator.codec.ace;

import ua.kpi.archivator.codec.ArchiveCodec;
import ua.kpi.archivator.codec.ArchiveIO;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;

final class AceLz {
    private static final int TREE_WIDTH = 11;
    private static final int SYMBOL_COUNT_BITS = 15;
    private static final int MODE_SYMBOL = 283;
    private static final int DICTIONARY_SIZE = 1 << 22;
    private static final int[] MAIN_WIDTHS = new int[276];
    private static final int[] LENGTH_WIDTHS = new int[256];
    private static final int[] WIDTH_WIDTHS = {3, 3, 3, 3, 3, 4, 4, 4, 4, 4, 4};

    static {
        Arrays.fill(MAIN_WIDTHS, 0, 256, 9);
        Arrays.fill(MAIN_WIDTHS, 260, MAIN_WIDTHS.length, 5);
        Arrays.fill(LENGTH_WIDTHS, 8);
    }

    private AceLz() { }

    static void compress(InputStream input, OutputStream output, ArchiveCodec.CompressionStrategy strategy)
            throws IOException {
        Huffman main = Huffman.build(MAIN_WIDTHS, TREE_WIDTH);
        Huffman lengths = Huffman.build(LENGTH_WIDTHS, TREE_WIDTH);
        Huffman widths = Huffman.build(WIDTH_WIDTHS, 7);
        BitOutput bits = new BitOutput(output);
        int blockSize = strategy == ArchiveCodec.CompressionStrategy.MAXIMUM
                ? (1 << SYMBOL_COUNT_BITS) - 1 : 16 * 1024;
        byte[] data;
        while ((data = input.readNBytes(blockSize)).length > 0) {
            var tokens = tokens(data, strategy.searchDepth());
            writeTree(bits, widths, MAIN_WIDTHS);
            writeTree(bits, widths, LENGTH_WIDTHS);
            bits.write(tokens.size(), SYMBOL_COUNT_BITS);
            for (Token token : tokens) {
                main.write(bits, token.symbol());
                if (token.symbol() >= 260) {
                    bits.write(token.distance(), Math.max(0, token.symbol() - 261));
                    lengths.write(bits, token.length());
                }
            }
        }
        bits.finish();
    }

    private record Token(int symbol, int distance, int length) { }

    private static ArrayList<Token> tokens(byte[] data, int depth) {
        var tokens = new ArrayList<Token>();
        var head = new HashMap<Integer, Integer>();
        int[] previous = new int[data.length];
        for (int position = 0; position < data.length; ) {
            int key = key(data, position);
            int candidate = head.getOrDefault(key, -1);
            int length = 0, distance = 0;
            int limit = Math.min(257, data.length - position);
            for (int attempt = 0; candidate >= 0 && attempt < depth; attempt++) {
                int count = 0;
                while (count < limit && data[candidate + count] == data[position + count]) count++;
                if (count > length) {
                    length = count;
                    distance = position - candidate;
                }
                if (length == limit) break;
                candidate = previous[candidate];
            }
            int consumed = 1;
            if (length >= 4) {
                int encodedDistance = distance - 1;
                tokens.add(new Token(260 + bitWidth(encodedDistance), encodedDistance,
                        length - minimumLength(encodedDistance)));
                consumed = length;
            } else {
                tokens.add(new Token(data[position] & 255, 0, 0));
            }
            int next = position + consumed;
            for (; position < next && position + 2 < data.length; position++) {
                Integer last = head.put(key(data, position), position);
                previous[position] = last == null ? -1 : last;
            }
            position = next;
        }
        return tokens;
    }

    private static int key(byte[] data, int offset) {
        if (offset + 2 >= data.length) return -1;
        return (data[offset] & 255) << 16 | (data[offset + 1] & 255) << 8 | (data[offset + 2] & 255);
    }

    private static void writeTree(BitOutput bits, Huffman tree, int[] widths) throws IOException {
        bits.write(widths.length - 1, 9);
        bits.write(0, 4);
        bits.write(10, 4);
        for (int width : WIDTH_WIDTHS) bits.write(width, 3);
        int previous = 0;
        for (int i = 0; i < widths.length; ) {
            int delta = Math.floorMod(widths[i] - previous, 10);
            if (delta == 0) {
                int run = 1;
                while (run < 19 && i + run < widths.length && widths[i + run] == previous) run++;
                if (run >= 4) {
                    tree.write(bits, 10);
                    bits.write(run - 4, 4);
                    i += run;
                    continue;
                }
            }
            tree.write(bits, delta);
            previous = widths[i++];
        }
    }

    static int bitWidth(int value) { return Integer.SIZE - Integer.numberOfLeadingZeros(value); }

    private static int minimumLength(int distance) { return distance <= 255 ? 2 : distance <= 8191 ? 3 : 4; }

    record Mode(int type, int parameter, int length) {
        static Mode read(Bits bits) throws IOException {
            int type = bits.read(8);
            return switch (type) {
                case 1 -> new Mode(type, bits.read(8), bits.read(17));
                case 2 -> new Mode(type, bits.read(8), 0);
                default -> new Mode(type, 0, 0);
            };
        }
    }

    record Block(byte[] data, Mode next) { }

    static final class Dictionary {
        private byte[] words;
        private int position;
        private int length;

        void reset() { position = 0; length = 0; }

        void append(int value) {
            if (words == null) words = new byte[DICTIONARY_SIZE];
            words[position] = (byte) value;
            position = (position + 1) & (DICTIONARY_SIZE - 1);
            if (length < DICTIONARY_SIZE) length++;
        }

        void append(byte[] data, int size) {
            for (int i = 0; i < size; i++) append(data[i]);
        }

        byte previous(int distance) throws IOException {
            if (distance <= 0 || distance > length) throw new IOException("Недійсна відстань LZ77 в ACE.");
            return words[(position - distance) & (DICTIONARY_SIZE - 1)];
        }
    }

    static final class Decoder {
        private final Dictionary dictionary;
        private final Bits bits;
        private final int[] distances = new int[4];
        private Huffman main, lengths;
        private int symbolsRemaining;
        private int pendingDistance, pendingLength;

        Decoder(Bits bits, Dictionary dictionary) {
            this.bits = bits;
            this.dictionary = dictionary;
        }

        Block read(long remaining, int chunkLimit) throws IOException {
            byte[] output = new byte[(int) Math.min(remaining, chunkLimit)];
            int produced = 0;
            while (produced < output.length) {
                if (pendingLength > 0) {
                    byte next = dictionary.previous(pendingDistance);
                    dictionary.append(next);
                    output[produced++] = next;
                    pendingLength--;
                    continue;
                }
                int symbol = mainSymbol();
                if (symbol < 256) {
                    dictionary.append(symbol);
                    output[produced++] = (byte) symbol;
                } else if (symbol == MODE_SYMBOL) {
                    return new Block(Arrays.copyOf(output, produced), Mode.read(bits));
                } else if (symbol < MODE_SYMBOL) {
                    prepareCopy(symbol);
                    if (pendingLength > remaining - produced) throw new IOException("Завеликий блок LZ77 в ACE.");
                } else {
                    throw new IOException("Невідомий символ LZ77 в ACE.");
                }
            }
            return new Block(output, null);
        }

        private int mainSymbol() throws IOException {
            if (symbolsRemaining == 0) {
                main = Huffman.read(bits, TREE_WIDTH, 285);
                lengths = Huffman.read(bits, TREE_WIDTH, 256);
                symbolsRemaining = bits.read(SYMBOL_COUNT_BITS);
                if (symbolsRemaining == 0) throw new IOException("Порожній блок символів ACE.");
            }
            symbolsRemaining--;
            return main.read(bits);
        }

        private void prepareCopy(int symbol) throws IOException {
            int distance;
            if (symbol < 260) {
                int offset = symbol - 256;
                distance = distances[offset];
                System.arraycopy(distances, 0, distances, 1, offset);
                pendingLength = lengths.read(bits) + (offset > 1 ? 3 : 2);
            } else {
                int width = symbol - 260;
                distance = width < 2 ? width : (1 << (width - 1)) + bits.read(width - 1);
                System.arraycopy(distances, 0, distances, 1, distances.length - 1);
                pendingLength = lengths.read(bits) + minimumLength(distance);
            }
            distances[0] = distance;
            pendingDistance = distance + 1;
        }
    }

    static final class Bits {
        private final InputStream input;
        private long pending;
        private int available;
        private boolean eof;

        Bits(InputStream input) { this.input = input; }

        int read(int width) throws IOException {
            int value = peek(width);
            consume(width);
            return value;
        }

        int peek(int width) throws IOException {
            while (available < width && !eof) {
                int first = input.read();
                if (first < 0) {
                    eof = true;
                } else {
                    pending = (pending << 32) | first | (ArchiveIO.le(input, 3) << 8);
                    available += 32;
                }
            }
            int shift = available - width;
            return (int) ((shift < 0 ? pending << -shift : pending >>> shift) & ((1L << width) - 1));
        }

        void consume(int width) throws IOException {
            if (width > available) throw new EOFException("Обрізаний потік стискання ACE.");
            available -= width;
            pending &= (1L << available) - 1;
        }

        int rice(int width, boolean signed) throws IOException {
            if (width > 30) throw new IOException("Некоректний код Райса в ACE.");
            long value = read(width);
            while (read(1) != 0) {
                value += 1L << width;
                if (value > Integer.MAX_VALUE) throw new IOException("Завеликий код Райса в ACE.");
            }
            int result = (int) value;
            return !signed ? result : (result & 1) == 0 ? result / 2 : -(result / 2) - 1;
        }
    }

    private static final class BitOutput {
        private final OutputStream output;
        private long word;
        private int used;

        BitOutput(OutputStream output) { this.output = output; }

        void write(int value, int width) throws IOException {
            while (width > 0) {
                int count = Math.min(width, 32 - used);
                width -= count;
                word = (word << count) | ((value >>> width) & ((1L << count) - 1));
                used += count;
                if (used == 32) {
                    ArchiveIO.le(output, word, 4);
                    word = 0;
                    used = 0;
                }
            }
        }

        void finish() throws IOException {
            if (used != 0) ArchiveIO.le(output, word << (32 - used), 4);
        }
    }

    static final class Huffman {
        private final int width;
        private final int[] codeBySymbol, lengths, symbols;

        Huffman(int width, int[] codeBySymbol, int[] lengths, int[] symbols) {
            this.width = width;
            this.codeBySymbol = codeBySymbol;
            this.lengths = lengths;
            this.symbols = symbols;
        }

        static Huffman read(Bits bits, int codeWidth, int count) throws IOException {
            int[] lengths = new int[Math.min(bits.read(9) + 1, count)];
            int lower = bits.read(4);
            int modulus = bits.read(4);
            int[] auxiliary = new int[modulus + 1];
            for (int i = 0; i < auxiliary.length; i++) auxiliary[i] = bits.read(3);
            Huffman tree = build(auxiliary, 7);
            for (int i = 0; i < lengths.length; ) {
                int symbol = tree.read(bits);
                if (symbol < modulus) lengths[i++] = symbol;
                else i += Math.min(bits.read(4) + 4, lengths.length - i);
            }
            int previous = 0;
            for (int i = 0; i < lengths.length; i++) {
                if (modulus != 0) previous = (lengths[i] + previous) % modulus;
                lengths[i] = previous == 0 ? 0 : previous + lower;
            }
            return build(lengths, codeWidth);
        }

        static Huffman build(int[] input, int width) throws IOException {
            int[] lengths = input.clone();
            int[] sorted = input.clone(), order = new int[lengths.length];
            for (int i = 0; i < lengths.length; i++) order[i] = i;
            sort(sorted, order, 0, order.length - 1);
            int used = 0;
            while (used < sorted.length && sorted[used] != 0) used++;
            if (used < 2) lengths[order[0]] = 1;
            int[] lookup = new int[1 << width];
            Arrays.fill(lookup, -1);
            int[] codes = new int[lengths.length];
            int position = 0;
            for (int i = Math.max(used, 1) - 1; i >= 0; i--) {
                int shift = width - sorted[i];
                if (shift < 0 || (1 << shift) > lookup.length - position)
                    throw new IOException("Некоректне дерево Гаффмана в ACE.");
                int symbol = order[i];
                codes[symbol] = position >>> (width - lengths[symbol]);
                Arrays.fill(lookup, position, position + (1 << shift), symbol);
                position += 1 << shift;
            }
            return new Huffman(width, codes, lengths, lookup);
        }

        private static void sort(int[] lengths, int[] symbols, int left, int right) {
            if (left >= right) return;
            int i = left, j = right, pivot = lengths[right];
            do {
                while (lengths[i] > pivot) i++;
                while (lengths[j] < pivot) j--;
                if (i <= j) {
                    swap(lengths, symbols, i, j);
                    i++;
                    j--;
                }
            } while (i < j);
            if (left + 1 < j) sort(lengths, symbols, left, j);
            else if (left < j && lengths[left] < lengths[j]) swap(lengths, symbols, left, j);
            if (i + 1 < right) sort(lengths, symbols, i, right);
            else if (i < right && lengths[i] < lengths[right]) swap(lengths, symbols, i, right);
        }

        private static void swap(int[] keys, int[] values, int a, int b) {
            int key = keys[a], value = values[a];
            keys[a] = keys[b];
            values[a] = values[b];
            keys[b] = key;
            values[b] = value;
        }

        int read(Bits bits) throws IOException {
            int symbol = symbols[bits.peek(width)];
            if (symbol < 0) throw new IOException("Невідомий код Гаффмана в ACE.");
            bits.consume(lengths[symbol]);
            return symbol;
        }

        void write(BitOutput bits, int symbol) throws IOException {
            bits.write(codeBySymbol[symbol], lengths[symbol]);
        }
    }
}
