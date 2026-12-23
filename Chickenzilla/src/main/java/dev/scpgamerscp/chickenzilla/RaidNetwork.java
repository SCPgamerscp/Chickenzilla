package dev.scpgamerscp.chickenzilla;

import java.util.Optional;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.*;
import net.minecraftforge.network.simple.SimpleChannel;

final class RaidNetwork {
  private static final String VERSION = "1";
  private static final SimpleChannel CHANNEL =
      NetworkRegistry.newSimpleChannel(
          Chickenzilla.id("raid"), () -> VERSION, VERSION::equals, VERSION::equals);
  static final int RULES = 0, BAR = 1, PREPARE = 2, FIRE = 3, CLEAR = 4, STOP_RAY = 5, BLOCK = 6;

  record Cue(int kind, int boss, int ticks, int total, Vec3 origin, Vec3 direction) {
    void write(FriendlyByteBuf b) {
      b.writeByte(kind);
      b.writeVarInt(boss).writeVarInt(ticks).writeVarInt(total);
      if (kind == FIRE) {
        b.writeDouble(origin.x).writeDouble(origin.y).writeDouble(origin.z);
        b.writeFloat((float) direction.x)
            .writeFloat((float) direction.y)
            .writeFloat((float) direction.z);
      }
    }

    static Cue read(FriendlyByteBuf b) {
      int k = b.readUnsignedByte(),
          id = b.readVarInt(),
          ticks = b.readVarInt(),
          total = b.readVarInt();
      return new Cue(
          k,
          id,
          ticks,
          total,
          k == FIRE ? new Vec3(b.readDouble(), b.readDouble(), b.readDouble()) : Vec3.ZERO,
          k == FIRE ? new Vec3(b.readFloat(), b.readFloat(), b.readFloat()) : Vec3.ZERO);
    }
  }

  static void register() {
    CHANNEL.registerMessage(
        0,
        Cue.class,
        Cue::write,
        Cue::read,
        (msg, ctx) -> {
          ctx.get()
              .enqueueWork(
                  () ->
                      DistExecutor.unsafeRunWhenOn(
                          Dist.CLIENT, () -> () -> ClientRaid.receive(msg)));
          ctx.get().setPacketHandled(true);
        },
        Optional.of(NetworkDirection.PLAY_TO_CLIENT));
  }

  static void send(ServerPlayer p, Cue m) {
    CHANNEL.send(PacketDistributor.PLAYER.with(() -> p), m);
  }

  static void cue(ServerPlayer p, int kind, int id, int ticks, int total) {
    send(p, new Cue(kind, id, ticks, total, Vec3.ZERO, Vec3.ZERO));
  }
}
