package com.blockmask;

import com.github.retrooper.packetevents.PacketEvents;
import org.bukkit.plugin.java.JavaPlugin;

public class BlockMaskPlugin extends JavaPlugin {
  @Override
  public void onEnable() {
    saveDefaultConfig();
    PacketEvents.getAPI().getEventManager().registerListener(new Masker(this));
  }
}
