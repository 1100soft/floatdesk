import android.os.SystemClock;
import dev.floatdesk.client.media.AudioJitterBuffer;
import dev.floatdesk.client.media.OpusDecoder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import kotlin.Unit;

/** The device's Opus codec accepts the configuration and loses no packet. Plays nothing. */
public final class OpusDecoderSmoke {
    static final int FRAME = 960;

    /** Peak of each packet's length of sound, while two packets at a time are in the decoder. */
    static List<Integer> decode(OpusDecoder decoder, List<byte[]> packets) {
        List<Short> left = new ArrayList<>();
        long end = SystemClock.elapsedRealtime() + 5000;
        int next = 0;
        while (next < packets.size() || decoder.getPending() > 0) {
            if (SystemClock.elapsedRealtime() > end) throw new AssertionError("Decoder stalled at packet " + next + ", pending " + decoder.getPending());
            decoder.drain(samples -> {
                ByteBuffer pcm = samples.order(ByteOrder.LITTLE_ENDIAN);
                while (pcm.remaining() >= 4) { left.add(pcm.getShort()); pcm.getShort(); }
                return Unit.INSTANCE;
            });
            while (next < packets.size() && decoder.getPending() < 2 && decoder.ready()) decoder.submit(packets.get(next++));
            SystemClock.sleep(1);
        }
        System.out.println("opus: " + packets.size() + " packets, " + left.size() + " samples");
        int expected = packets.size() * FRAME;
        // Only the encoder's lead may be missing.
        if (left.size() > expected || left.size() < expected - 400) throw new AssertionError("Expected about " + expected + " samples, got " + left.size());
        List<Integer> peaks = new ArrayList<>();
        for (int at = 0; at + FRAME <= left.size(); at += FRAME) {
            int peak = 0;
            for (short sample : left.subList(at, at + FRAME)) peak = Math.max(peak, Math.abs(sample));
            peaks.add(peak);
        }
        return peaks;
    }

    public static void main(String[] args) {
        List<byte[]> packets = new ArrayList<>();
        ByteBuffer tone = ByteBuffer.wrap(OpusToneFixture.DATA);
        while (tone.hasRemaining()) { byte[] packet = new byte[tone.getShort()]; tone.get(packet); packets.add(packet); }
        int silenceAt = packets.size();
        for (int i = 0; i < 5; i++) packets.add(AudioJitterBuffer.Companion.getSilence());
        long started = SystemClock.elapsedRealtime();
        try (OpusDecoder decoder = new OpusDecoder()) {
            List<Integer> peaks = decode(decoder, packets);
            System.out.println("opus: peaks " + peaks + " in " + (SystemClock.elapsedRealtime() - started) + " ms");
            for (int i = 1; i < silenceAt - 1; i++) if (peaks.get(i) < 2000) throw new AssertionError("Tone missing in packet " + i);
            if (peaks.get(silenceAt + 2) > 20) throw new AssertionError("The replacement for lost packets is audible");
        }
        System.out.println("PASS: Opus configuration, every packet decoded, silent replacement");
    }
}
