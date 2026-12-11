package ua.kpi.archivator.codec.ace;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

import static ua.kpi.archivator.codec.ace.AceLz.*;

final class AceFilters {
    private static final int CHUNK_SIZE = 64 * 1024;
    private static final byte[] EMPTY = new byte[0];

    private AceFilters() { }

    static void decode(InputStream input, OutputStream output, long size, int method, Dictionary dictionary)
            throws IOException {
        if (size == 0) return;
        Bits bits = new Bits(input);
        Decoder lz = new Decoder(bits, dictionary);
        if (method == 1) {
            for (long remaining = size; remaining > 0; ) {
                Block block = lz.read(remaining, CHUNK_SIZE);
                if (block.next() != null) throw new IOException("Неприпустима зміна режиму в ACE 1.x.");
                output.write(block.data());
                remaining -= block.data().length;
            }
        } else {
            blocked(bits, lz, dictionary, output, size);
        }
    }

    private static void blocked(Bits bits, Decoder lz, Dictionary dictionary, OutputStream output, long size)
            throws IOException {
        Mode mode = new Mode(0, 0, 0);
        Sound sound = null;
        Picture picture = null;
        int delta = 0;
        byte[] exeTail = EMPTY;
        for (long position = 0; position < size; ) {
            long remaining = size - position;
            Block block;
            byte[] decoded;
            switch (mode.type()) {
                case 0, 2 -> {
                    if (exeTail.length >= remaining) {
                        if (mode.type() == 2) undoExecutable(exeTail, position, mode.parameter(), false);
                        output.write(exeTail);
                        return;
                    }
                    block = lz.read(remaining - exeTail.length, CHUNK_SIZE);
                    decoded = concat(exeTail, block.data());
                    exeTail = EMPTY;
                    if (mode.type() == 2) {
                        boolean keepTail = decoded.length < remaining && (block.next() == null
                                || block.next().type() == 0 || block.next().type() == 2);
                        int ready = undoExecutable(decoded, position, mode.parameter(), keepTail);
                        if (ready < decoded.length) {
                            exeTail = Arrays.copyOfRange(decoded, ready, decoded.length);
                            decoded = Arrays.copyOf(decoded, ready);
                        }
                    }
                }
                case 1 -> {
                    block = deltaBlock(lz, mode, remaining);
                    byte[] reordered = block.data();
                    int stride = mode.parameter();
                    decoded = new byte[reordered.length];
                    if (reordered.length != 0) {
                        for (int i = 0; i < reordered.length; i++) {
                            delta = (delta + reordered[i]) & 255;
                            reordered[i] = (byte) delta;
                        }
                        int planeSize = reordered.length / stride;
                        for (int i = 0; i < decoded.length; i++)
                            decoded[i] = reordered[(i % stride) * planeSize + i / stride];
                    }
                }
                case 3, 4, 5, 6 -> {
                    block = sound.read(bits, remaining);
                    decoded = block.data();
                    dictionary.append(decoded, decoded.length);
                }
                case 7 -> {
                    block = picture.read(bits, remaining);
                    decoded = block.data();
                    dictionary.append(decoded, decoded.length);
                }
                default -> throw new IOException("Невідомий режим стискання ACE 2.x: " + mode.type());
            }
            output.write(decoded);
            position += decoded.length;
            if (position < size && block.next() != null) {
                Mode next = block.next();
                if (next.type() != mode.type()) {
                    if (next.type() >= 3 && next.type() <= 6) sound = new Sound(next.type());
                    if (next.type() == 7) picture = new Picture(bits, size - position);
                }
                mode = next;
            }
        }
    }

    private static Block deltaBlock(Decoder lz, Mode mode, long remaining) throws IOException {
        int length = mode.length(), stride = mode.parameter();
        if (length == 0 || stride == 0 || length % stride != 0 || length > remaining)
            throw new IOException("Некоректний дельта-блок ACE 2.x.");
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(length);
        Mode next = null;
        while (buffer.size() < length) {
            Block part = lz.read(length - buffer.size(), length);
            buffer.write(part.data());
            if (part.next() != null) {
                if (next != null) throw new IOException("Повторна зміна режиму в дельта-блоці ACE.");
                next = part.next();
                if (buffer.size() == 0) return new Block(EMPTY, next);
            }
        }
        return new Block(buffer.toByteArray(), next);
    }

    private static byte[] concat(byte[] prefix, byte[] data) {
        if (prefix.length == 0) return data;
        byte[] combined = Arrays.copyOf(prefix, prefix.length + data.length);
        System.arraycopy(data, 0, combined, prefix.length, data.length);
        return combined;
    }

    private static int undoExecutable(byte[] data, long position, int mode, boolean keepTail) {
        int i = 0;
        for (; i + 4 < data.length; i++) {
            int opcode = data[i] & 255;
            if (opcode != 0xe8 && opcode != 0xe9) continue;
            int bytes = opcode == 0xe8 && mode != 0 ? 4 : 2;
            int address = 0;
            for (int j = 0; j < bytes; j++) address |= (data[i + 1 + j] & 255) << (j * 8);
            address -= (int) (position + i);
            for (int j = 0; j < bytes; j++) data[i + 1 + j] = (byte) (address >>> (j * 8));
            i += bytes;
        }
        if (keepTail) {
            for (; i < data.length; i++) {
                int opcode = data[i] & 255;
                if (opcode == 0xe8 || opcode == 0xe9) return i;
            }
        }
        return data.length;
    }

    private static final class Sound {
        private static final int[][] CHANNEL_ORDER = {{0, 0, 0, 0}, {0, 1, 0, 1}, {0, 1, 0, 2}, {1, 0, 2, 0}};
        private static final int CHANGE_MODE = 288;
        private final int[] order;
        private final Channel[] channels;
        private final Huffman[] trees;
        private int symbols, cycle;

        Sound(int mode) {
            order = CHANNEL_ORDER[mode - 3];
            channels = new Channel[Math.min(mode - 2, 3)];
            for (int i = 0; i < channels.length; i++) channels[i] = new Channel(i * 3);
            trees = new Huffman[channels.length * 3];
        }

        Block read(Bits bits, long remaining) throws IOException {
            byte[] bytes = new byte[(int) Math.min(remaining, CHUNK_SIZE)];
            for (int i = 0; i < bytes.length; i++) {
                Channel channel = channels[order[cycle]];
                if (channel.state != 2) {
                    int model = channel.modelBase + (channel.state == 0 ? channel.adaptiveModel : 2);
                    channel.code = symbol(bits, model);
                    if (channel.code == CHANGE_MODE) {
                        cycle = 0;
                        return new Block(Arrays.copyOf(bytes, i), Mode.read(bits));
                    }
                }
                int value = channel.difference();
                byte sample = (byte) (value + channel.predict());
                bytes[i] = sample;
                channel.adjust(sample);
                cycle = (cycle + 1) & 3;
            }
            return new Block(bytes, null);
        }

        private int symbol(Bits bits, int model) throws IOException {
            if (symbols == 0) {
                for (int i = 0; i < trees.length; i++) trees[i] = Huffman.read(bits, 10, 290);
                symbols = bits.read(15);
                if (symbols == 0) throw new IOException("Порожній звуковий блок ACE 2.x.");
            }
            symbols--;
            return trees[model].read(bits);
        }

        private static final class Channel {
            private final int modelBase;
            private final int[] history = new int[4], coefficients = new int[4], errors = new int[9];
            private final int[] predictorErrors = new int[2], previousErrors = new int[2];
            private int lastSample, counter, adaptiveCount;
            private int state, code, adaptiveModel;

            Channel(int modelBase) { this.modelBase = modelBase; }

            int difference() {
                int value = 0;
                if (state == 0) {
                    if (code >= 32) {
                        value = code - 32;
                        adaptiveCount = (adaptiveCount * 7 >> 3) + value;
                        adaptiveModel = adaptiveCount > 40 ? 1 : 0;
                    } else state = 2;
                } else if (state == 1) {
                    value = code;
                    state = 0;
                }
                if (state == 2) {
                    if (code == 0) state = 1;
                    else code--;
                }
                return (value & 1) == 0 ? value >> 1 : 255 - (value >> 1);
            }

            int predict() { return predictorErrors[0] > predictorErrors[1] ? lastSample : model(); }

            int model() {
                int prediction = 8 * lastSample;
                for (int i = 0; i < history.length; i++) prediction += coefficients[i] * history[i];
                return (prediction >> 3) & 255;
            }

            void adjust(byte sample) {
                counter++;
                int difference = (byte) (model() - sample);
                for (int i = 0; i < history.length; i++) {
                    errors[2 * i] += Math.abs((difference << 3) - history[i]);
                    errors[2 * i + 1] += Math.abs((difference << 3) + history[i]);
                }
                errors[8] += Math.abs(difference << 3);
                int delta = (byte) (sample - lastSample);
                predictorErrors[0] += bitWidth(Math.abs(difference));
                predictorErrors[1] += bitWidth(Math.abs(delta));
                lastSample = sample;
                if ((counter & 31) == 0) {
                    int best = 0;
                    for (int i = 1; i < errors.length; i++) if (errors[i] < errors[best]) best = i;
                    Arrays.fill(errors, 0);
                    if (best != 8) {
                        int i = best >> 1;
                        if ((best & 1) == 0 && coefficients[i] >= -16) coefficients[i]--;
                        if ((best & 1) != 0 && coefficients[i] <= 16) coefficients[i]++;
                    }
                    if ((counter & 255) == 0) {
                        for (int i = 0; i < 2; i++) {
                            predictorErrors[i] -= previousErrors[i];
                            previousErrors[i] = predictorErrors[i];
                        }
                    }
                }
                history[3] = history[2];
                history[2] = history[1];
                history[1] = delta - history[0];
                history[0] = delta;
            }
        }
    }

    private static final class Picture {
        private final int width, planes;
        private final Context[][] contexts = new Context[2][365];
        private byte[] previousRow, pending = EMPTY;
        private int pendingIndex;

        Picture(Bits bits, long remaining) throws IOException {
            width = bits.rice(12, false);
            planes = bits.rice(2, false);
            if (width < 1 || width > Math.min(remaining, 1 << 24) || planes < 1 || planes > width)
                throw new IOException("Некоректний розмір зображення в ACE 2.x.");
            previousRow = new byte[width + planes];
            for (Context[] model : contexts)
                for (int i = 0; i < model.length; i++) model[i] = new Context();
        }

        Block read(Bits bits, long remaining) throws IOException {
            byte[] data = new byte[(int) Math.min(remaining, CHUNK_SIZE)];
            int size = 0;
            while (size < data.length) {
                if (pendingIndex == pending.length) {
                    if (bits.read(1) == 0) return new Block(Arrays.copyOf(data, size), Mode.read(bits));
                    pending = row(bits);
                    pendingIndex = 0;
                }
                int count = Math.min(data.length - size, pending.length - pendingIndex);
                System.arraycopy(pending, pendingIndex, data, size, count);
                pendingIndex += count;
                size += count;
            }
            return new Block(data, null);
        }

        private byte[] row(Bits bits) throws IOException {
            byte[] row = new byte[previousRow.length];
            for (int plane = 0; plane < planes; plane++) {
                int predictorType = plane == 0 ? 0 : bits.read(2);
                if (predictorType > 2) throw new IOException("Невідомий предиктор зображення ACE 2.x.");
                Pixel pixel = new Pixel(predictorType);
                Context[] model = contexts[plane == 0 ? 0 : 1];
                pixel.nextAbove(previousRow[plane] & 255, plane == 0 ? 0 : previousRow[plane - 1] & 255);
                for (int column = plane; column < width; column += planes) {
                    pixel.shift();
                    pixel.nextAbove(previousRow[column + planes] & 255, previousRow[column + planes - 1] & 255);
                    int value = pixel.decode(bits, model[pixel.context()]);
                    row[column] = (byte) (predictorType == 0 ? value
                            : value + pixel.reference(column == 0 ? 0 : row[column - 1] & 255) - 128);
                }
            }
            previousRow = row;
            return Arrays.copyOf(row, width);
        }

        private static final class Context {
            int used, predictor;
            long average = 4;
            final int[] errors = new int[4];
        }

        private static final class Pixel {
            private final int type;
            private int above, left, corner, next, value;

            Pixel(int type) {
                this.type = type;
                if (type != 0) above = left = corner = value = 128;
            }

            int reference(int pixel) { return type == 2 ? pixel * 11 >> 4 : pixel; }

            void nextAbove(int pixel, int ref) { next = type == 0 ? pixel : (128 + pixel - reference(ref)) & 255; }

            void shift() { corner = above; above = next; left = value; }

            int context() {
                return Math.abs(81 * quantize(next - above) + 9 * quantize(above - corner) + quantize(corner - left));
            }

            int decode(Bits bits, Context context) throws IOException {
                int divisor = ++context.used;
                long average = context.average / divisor;
                if (average > Integer.MAX_VALUE) throw new IOException("Недійсні дані зображення в ACE.");
                int error = bits.rice(bitWidth((int) average), true);
                value = (prediction(context.predictor) + error) & 255;
                context.average += Math.abs((long) error);
                if (divisor == 128) { context.used /= 2; context.average /= 2; }
                int best = 0, max = 0;
                for (int i = 0; i < 4; i++) {
                    int residual = (byte) (value - prediction(i));
                    context.errors[i] += bitWidth(residual < 0 ? -2 * residual - 1 : 2 * residual);
                    if (context.errors[i] < context.errors[best]) best = i;
                    max = Math.max(max, context.errors[i]);
                }
                context.predictor = best;
                if (max > 127) for (int i = 0; i < 4; i++) context.errors[i] >>= 1;
                return value;
            }

            private int prediction(int id) {
                return switch (id) {
                    case 0 -> above;
                    case 1 -> left;
                    case 2 -> (above + left) >> 1;
                    default -> (above + left - corner) & 255;
                };
            }

            private static int quantize(int value) {
                if (value < -20) return -4;
                if (value < -6) return -3;
                if (value < -2) return -2;
                if (value < 0) return -1;
                if (value <= 2) return value == 0 ? 0 : 1;
                if (value <= 6) return 2;
                return value <= 20 ? 3 : 4;
            }
        }
    }
}
