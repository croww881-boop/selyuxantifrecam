package id.selyux.antifreecam;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.Column;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChunkData;

import java.util.UUID;

/**
 * Menulis ulang packet chunk: blok di rentang lapisan diganti blok palsu
 * (kecuali lapisan yang sedang "dibuka" untuk player itu dan kolom laut).
 */
public final class ChunkPacketListener extends PacketListenerAbstract {

    private final CoverManager manager;

    public ChunkPacketListener(CoverManager manager) {
        super(PacketListenerPriority.NORMAL);
        this.manager = manager;
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.getPacketType() != PacketType.Play.Server.CHUNK_DATA) return;

        User user = event.getUser();
        UUID id = user.getUUID();
        if (id == null) return;

        CoverManager.PState st = manager.state(id);
        if (st == null || st.bypass()) return;
        CoverManager.WorldRule rule = manager.rule(st.worldName());
        if (rule == null) return;

        WrapperPlayServerChunkData wrapper = new WrapperPlayServerChunkData(event);
        Column column = wrapper.getColumn();
        BaseChunk[] sections = column.getChunks();

        int cx = column.getX();
        int cz = column.getZ();
        int revealed = st.masks().getOrDefault(CoverManager.key(cx, cz), 0);
        int ocean = manager.oceanMask(st.world(), cx, cz);
        int minSection = st.minY() >> 4;

        boolean changed = false;
        CoverManager.Layer[] layers = rule.layers();
        for (int i = 0; i < layers.length; i++) {
            if (((revealed >> i) & 1) != 0) continue; // lapisan ini dibuka untuk player ini
            CoverManager.Layer l = layers[i];
            for (int y = l.top(); y >= l.bottom(); y--) {
                int si = (y >> 4) - minSection;
                if (si < 0 || si >= sections.length) continue;
                BaseChunk sec = sections[si];
                if (sec == null) continue;
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        if (CoverManager.isOceanColumn(ocean, x, z)) continue;
                        sec.set(x, y & 15, z, l.stateId());
                        changed = true;
                    }
                }
            }
        }

        if (changed) event.markForReEncode(true);
    }
}
