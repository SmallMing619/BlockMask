package com.blockmask;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.Column;
import com.github.retrooper.packetevents.protocol.world.chunk.TileEntity;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateType;
import com.github.retrooper.packetevents.protocol.world.states.type.StateValue;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChunkData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class Masker extends PacketListenerAbstract {
  private final String permission;
  private final List<String> keep;
  private final Map<Long, Integer> cache = new ConcurrentHashMap<>();

  private static Field teField;
  private static boolean teTried;

  public Masker(BlockMaskPlugin plugin) {
    this.permission = plugin.getConfig().getString("permission", "blockmask.see");
    this.keep = plugin.getConfig().getStringList("keep");
  }

  // ---------- 規則 ----------

  private boolean matches(String pattern, String name) {
    boolean s = pattern.startsWith("*"), e = pattern.endsWith("*");
    if (s && e && pattern.length() > 2) return name.contains(pattern.substring(1, pattern.length() - 1));
    if (s) return name.endsWith(pattern.substring(1));
    if (e) return name.startsWith(pattern.substring(0, pattern.length() - 1));
    return name.equals(pattern);
  }

  private boolean shouldKeep(String name) {
    for (String p : keep) if (matches(p, name)) return true;
    return false;
  }

  private String targetOf(String name) {
    if (name.endsWith("_candle") || name.equals("candle")) return "white_candle";
    if (name.endsWith("glass_pane")) return "glass_pane";
    if (name.endsWith("glass")) return "glass";
    if (name.endsWith("_trapdoor")) return "oak_trapdoor";
    if (name.endsWith("_wall")) return "cobblestone_wall";
    if (name.endsWith("_slab")) return "stone_slab";
    if (name.endsWith("_stairs")) return "stone_stairs";
    if (name.endsWith("_shelf")) return "oak_shelf";
    return "stone";
  }

  private int compute(ClientVersion v, int id) {
    WrappedBlockState s = WrappedBlockState.getByGlobalId(v, id);
    StateType t = s.getType();
    if (t.isAir()) return id;
    String name = t.getName();
    if (name.startsWith("minecraft:")) name = name.substring(10);
    if (shouldKeep(name)) return id;

    String target = targetOf(name);
    if (target.equals(name)) return id;

    try {
      WrappedBlockState n = WrappedBlockState.getByString(v, "minecraft:" + target, true);
      if (!target.equals("stone")) {
        // 朝向、上下半、開關、含水、蠟燭數量/點燃等屬性，目標有就照搬
        for (Map.Entry<StateValue, Object> en : s.getInternalData().entrySet()) {
          StateValue k = en.getKey();
          if (n.hasProperty(k)) {
            try { n.setData(k, en.getValue()); } catch (Throwable ignore) { }
          }
        }
      }
      return n.getGlobalId();
    } catch (Throwable ex) {
      return WrappedBlockState.getByString(v, "minecraft:stone").getGlobalId();
    }
  }

  private int map(ClientVersion v, int id) {
    long key = ((long) v.getProtocolVersion() << 32) | (id & 0xFFFFFFFFL);
    return cache.computeIfAbsent(key, k -> compute(v, id));
  }

  private static void clearTileEntities(Column col) {
    try {
      if (!teTried) {
        teTried = true;
        teField = Column.class.getDeclaredField("tileEntities");
        teField.setAccessible(true);
      }
      if (teField != null) teField.set(col, new TileEntity[0]);
    } catch (Throwable t) {
      teField = null;
    }
  }

  // ---------- 封包 ----------

  private boolean masked(PacketSendEvent e) {
    if (e.getUser() == null || e.getUser().getUUID() == null) return true;
    Player p = Bukkit.getPlayer(e.getUser().getUUID());
    return p == null || !p.hasPermission(permission);
  }

  @Override
  public void onPacketSend(PacketSendEvent e) {
    var type = e.getPacketType();
    if (type != PacketType.Play.Server.CHUNK_DATA
        && type != PacketType.Play.Server.BLOCK_CHANGE
        && type != PacketType.Play.Server.MULTI_BLOCK_CHANGE
        && type != PacketType.Play.Server.BLOCK_ENTITY_DATA) return;
    if (!masked(e)) return;

    ClientVersion v = e.getUser().getClientVersion();

    if (type == PacketType.Play.Server.CHUNK_DATA) {
      WrapperPlayServerChunkData w = new WrapperPlayServerChunkData(e);
      Column col = w.getColumn();
      for (BaseChunk c : col.getChunks()) {
        if (c == null) continue;
        for (int x = 0; x < 16; x++)
          for (int y = 0; y < 16; y++)
            for (int z = 0; z < 16; z++) {
              int id = c.get(v, x, y, z).getGlobalId();
              int m = map(v, id);
              if (m != id) c.set(v, x, y, z, m);
            }
      }
      clearTileEntities(col);
      e.markForReEncode(true);

    } else if (type == PacketType.Play.Server.BLOCK_CHANGE) {
      WrapperPlayServerBlockChange w = new WrapperPlayServerBlockChange(e);
      w.setBlockID(map(v, w.getBlockId()));
      e.markForReEncode(true);

    } else if (type == PacketType.Play.Server.MULTI_BLOCK_CHANGE) {
      WrapperPlayServerMultiBlockChange w = new WrapperPlayServerMultiBlockChange(e);
      for (var b : w.getBlocks()) b.setBlockId(map(v, b.getBlockId()));
      e.markForReEncode(true);

    } else {
      e.setCancelled(true);
    }
  }
}
