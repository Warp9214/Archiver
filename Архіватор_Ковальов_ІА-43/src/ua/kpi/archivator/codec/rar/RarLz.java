package ua.kpi.archivator.codec.rar;

import ua.kpi.archivator.codec.ArchiveIO;
import ua.kpi.archivator.codec.Deflate;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class RarLz {
    private final byte[] window;
    private long count, start, expected;
    private OutputStream output;
    private final int[] repeats = new int[4];
    private int lastLength;
    private Deflate.Huffman main, distances, align, lengths;
    private final List<Filter> filters = new ArrayList<>();

    RarLz(long dictionary) throws IOException {
        if (dictionary < 1 || dictionary > 256L*1024*1024)
            throw new IOException("Словник RAR перевищує підтримувані 256 МіБ.");
        window = new byte[(int)dictionary];
    }
    void begin(OutputStream output,long size) throws IOException {
        if (size < 0) throw broken();
        this.output = output; start = count; expected = size; filters.clear();
    }
    void stored(InputStream input,long size) throws IOException {
        byte[] data = new byte[65536];
        long left = size;
        while (left > 0) {
            int n = input.read(data,0,(int)Math.min(left,data.length));
            if (n < 0) throw broken();
            for (int i = 0; i < n; i++) put(data[i]&255);
            left -= n;
        }
    }
    void rar5(ArchiveIO.Limited input) throws IOException {
        boolean last = false;
        while (!last) {
            int flags = ArchiveIO.byteValue(input), checksum = ArchiveIO.byteValue(input);
            int bytes = ((flags>>>3)&3)+1;
            if (bytes > 3) throw broken();
            int size = 0, check = 0x5a ^ flags;
            for (int n = 0; n < bytes; n++) { int value = ArchiveIO.byteValue(input); size |= value << (8*n); check ^= value; }
            if (check != checksum || size < 1 || size > input.remaining()) throw broken();
            Bits bits = new Bits(ArchiveIO.bytes(input,size),8L*(size-1)+(flags&7)+1);
            if ((flags&128) != 0) tables(bits);
            if (main == null) throw broken();
            while (bits.position < bits.limit) {
                int value = main.read(bits);
                if (value < 256) put(value);
                else if (value == 256) filter(bits);
                else if (value == 257) { if (lastLength > 0) copy(repeats[0],lastLength); }
                else if (value < 262) {
                    int distance = repeat(value-258), length = length5(lengths.read(bits),bits);
                    copy(distance,length); lastLength = length;
                } else {
                    int length = length5(value-262,bits), slot = distances.read(bits);
                    int extra = slot < 4 ? 0 : (slot-2)>>>1;
                    long distance = slot < 4 ? slot+1L : ((long)(2|(slot&1)) << extra)+1;
                    if (extra >= 4) distance += ((long)bits.get(extra-4)<<4)+align.read(bits);
                    else distance += bits.get(extra);
                    if (distance > Integer.MAX_VALUE) throw broken();
                    length += (distance > 256 ? 1 : 0)+(distance > 8192 ? 1 : 0)+(distance > 262144 ? 1 : 0);
                    remember((int)distance); copy((int)distance,length); lastLength = length;
                }
            }
            last = (flags&64) != 0;
        }
        if (input.remaining() != 0 || count-start != expected) throw broken();
    }
    private static int length5(int slot,Bits bits) throws IOException {
        int extra = slot < 8 ? 0 : (slot>>>2)-1;
        return 2+(slot < 8 ? slot : ((4|(slot&3)) << extra)+bits.get(extra));
    }
    private void tables(Bits bits) throws IOException {
        int[] level = new int[20];
        for (int pos = 0; pos < level.length;) {
            int value = bits.get(4);
            if (value == 15) {
                int zeros = bits.get(4);
                if (zeros != 0) {
                    if (pos+zeros+2 > level.length) throw broken();
                    pos += zeros+2; continue;
                }
            }
            level[pos++] = value;
        }
        Deflate.Huffman code = new Deflate.Huffman(level);
        int[] all = new int[430];
        for (int pos = 0; pos < all.length;) {
            int value = code.read(bits);
            if (value < 16) { all[pos] = value; pos++; }
            else {
                if ((value == 16 || value == 17) && pos == 0) throw broken();
                int count = value == 16 || value == 18 ? 3+bits.get(3) : 11+bits.get(7);
                if (pos+count > all.length) throw broken();
                int repeated = value < 18 ? all[pos-1] : 0;
                Arrays.fill(all,pos,pos+count,repeated); pos += count;
            }
        }
        int m = 306, d = 64, a = 16;
        main = new Deflate.Huffman(Arrays.copyOfRange(all,0,m));
        distances = new Deflate.Huffman(Arrays.copyOfRange(all,m,m+d));
        align = new Deflate.Huffman(Arrays.copyOfRange(all,m+d,m+d+a));
        lengths = new Deflate.Huffman(Arrays.copyOfRange(all,m+d+a,all.length));
    }
    private void put(int value) throws IOException {
        if (count-start >= expected) throw broken();
        window[(int)(count%window.length)] = (byte)value;
        count++; output.write(value);
    }
    private void copy(int distance,int length) throws IOException {
        if (distance < 1 || distance > window.length || distance > count) throw broken();
        for (int n = 0; n < length; n++) put(window[(int)((count-distance)%window.length)]&255);
    }
    private void remember(int distance) { System.arraycopy(repeats,0,repeats,1,3); repeats[0] = distance; }
    private int repeat(int index) throws IOException {
        int distance = repeats[index];
        if (distance < 1) throw broken();
        System.arraycopy(repeats,0,repeats,1,index); repeats[0] = distance; return distance;
    }
    private record Filter(long start,int size,int type,int channels) { }
    private void filter(Bits bits) throws IOException {
        long offset = count-start+smallInt(bits), size = smallInt(bits);
        int type = bits.get(3), channels = type == 0 ? bits.get(5)+1 : 1;
        if (size > 4*1024*1024 || offset > expected-size || offset < 0 || type > 3 || filters.size() >= 8192
                || !filters.isEmpty() && offset < filters.get(filters.size()-1).start+filters.get(filters.size()-1).size) throw broken();
        filters.add(new Filter(offset,(int)size,type,channels));
    }
    private static long smallInt(Bits bits) throws IOException {
        int bytes = bits.get(2)+1; long value = 0;
        for (int n = 0; n < bytes; n++) value |= (long)bits.get(8) << (8*n);
        return value;
    }
    void applyFilters(Path raw) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(raw.toFile(),"rw")) {
            for (Filter filter : filters) {
                byte[] data = new byte[filter.size]; file.seek(filter.start); file.readFully(data);
                if (filter.type == 0) {
                    byte[] decoded = new byte[data.length]; int input = 0;
                    for (int channel = 0; channel < filter.channels; channel++) {
                        int previous = 0;
                        for (int pos = channel; pos < data.length; pos += filter.channels) decoded[pos] = (byte)(previous = (previous-data[input++])&255);
                    }
                    data = decoded;
                } else if (filter.type == 3) {
                    for (int pos = 0; pos+4 <= data.length; pos += 4) if ((data[pos+3]&255) == 0xeb) {
                        long value = ArchiveIO.le(data,pos,4)-((filter.start+pos)>>>2);
                        set32(data,pos,(value&0xffffff)|0xeb000000L);
                    }
                } else {
                    for (int pos = 0; pos+5 <= data.length; pos++) if ((data[pos]&255) == 0xe8 || filter.type == 2 && (data[pos]&255) == 0xe9) {
                        long offset = (filter.start+pos+1)&0xffffff, value = ArchiveIO.le(data,pos+1,4);
                        if (value < 0x1000000) set32(data,pos+1,value-offset);
                        else if (value > 0xffffffffL-offset) set32(data,pos+1,value+0x1000000);
                        pos += 4;
                    }
                }
                file.seek(filter.start); file.write(data);
            }
        }
    }
    private static void set32(byte[] data,int offset,long value) { for (int n = 0; n < 4; n++) data[offset+n] = (byte)(value >>> (8*n)); }
    private static final class Bits implements Deflate.BitSource {
        final InputStream input; final long limit; long position; int value, remaining;
        Bits(byte[] data,long limit) { this(new java.io.ByteArrayInputStream(data),limit); }
        Bits(InputStream input,long limit) { this.input = input; this.limit = limit; }
        public int get(int width) throws IOException {
            if (width < 0 || width > 31 || width > limit-position) throw broken();
            int result = 0;
            for (int n = 0; n < width; n++,position++) {
                if (remaining == 0) { value = ArchiveIO.byteValue(input); remaining = 8; }
                result = (result<<1)|((value >>> --remaining)&1);
            }
            return result;
        }
        void align() throws IOException { long next = (position+7)&~7L; if (next > limit) throw broken(); position = next; remaining = 0; }
    }
    private static IOException broken() { return new IOException("Пошкоджений LZ/Huffman-потік RAR."); }
}
