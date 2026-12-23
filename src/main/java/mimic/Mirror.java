package mimic;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

// everything the True Mirror does
class Mirror {
    private final Mimic m;

    Mirror(Mimic m) {
        this.m = m;
    }

    // the True Mirror: see yourself, and bind it once you know enough
    void use(MinecraftServer server, ServerPlayer player, String name) {
        if (!player.getMainHandItem().getHoverName().getString().equals("True Mirror")) return;
        long pages = m.number("page." + name);
        if (m.spot != null && m.spot.distanceTo(player.position()) < 8 && pages >= 10) {
            m.vanish(server);
            m.data.setProperty("bound", "yes");
            m.run(server, "give " + name + " minecraft:totem_of_undying");
            m.tell(server, name, "ENDING 1: The face in the glass is yours. It stays in the glass.");
            return;
        }
        boolean sneaking = player.isShiftKeyDown();
        long cracks = m.number("cracks." + name);
        // repair: hold glass in the other hand
        if (cracks > 0 && player.getOffhandItem().is(Items.GLASS)) {
            player.getOffhandItem().shrink(1);
            m.data.setProperty("cracks." + name, String.valueOf(cracks - 1));
            m.sound(server, name, "minecraft:block.glass.place");
            return;
        }
        if (cracks >= 5) {
            m.tell(server, name, "The mirror is too cracked. Hold glass in your other hand.");
            return;
        }
        if (sneaking) {
            mirrorPower(server, player, name, pages);
            return;
        }
        if (m.ticks % 100 != 0) return;
        mirrorEvent(server, player, name);
        String[] seen = {"Your reflection looks fine.", "Your reflection is a little late.",
            "Your reflection is taller than you.", "Your reflection's hands are dark.", "There is no reflection. Only it."};
        m.tell(server, name, seen[Math.min(4, (100 - m.sanity(name)) / 20)]);
        m.run(server, "effect give @e[tag=mimic] minecraft:glowing 3");
        if (m.random.nextInt(4) == 0) m.jumpscare(server, name);
    }

    // sneaking with the mirror: flash, compass, or reading your reflection
    private void mirrorPower(MinecraftServer server, ServerPlayer player, String name, long pages) {
        if (m.number("clock") - m.number("flash." + name) < 200) return;
        m.data.setProperty("flash." + name, String.valueOf(m.number("clock")));
        if (m.spot != null && m.spot.distanceTo(player.position()) < 16) {
            // flash: banish it, at the price of a crack
            m.run(server, "execute at " + name + " run particle minecraft:end_rod ~ ~1 ~ 1 1 1 0.2 100 force " + name);
            m.sound(server, name, "minecraft:block.glass.break");
            m.data.setProperty("cracks." + name, String.valueOf(m.number("cracks." + name) + 1));
            m.vanish(server);
        } else if (m.spot != null) {
            // compass: which way it is
            double dx = m.spot.x - player.getX();
            double dz = m.spot.z - player.getZ();
            String way = Math.abs(dx) > Math.abs(dz) ? (dx > 0 ? "east" : "west") : (dz > 0 ? "south" : "north");
            m.tell(server, name, "In the glass, something moves to the " + way + ".");
        } else {
            m.tell(server, name, "Sanity " + m.sanity(name) + ". Pages " + pages + " of " + Mimic.LORE.length
                    + ". Cracks " + m.number("cracks." + name) + " of 5.");
            for (ServerPlayer other : server.getPlayerList().getPlayers()) {
                String friend = other.getScoreboardName();
                if (!friend.equals(name)) {
                    m.tell(server, name, friend + "'s reflection is " + (m.sanity(friend) < 40 ? "wrong." : "still theirs."));
                }
            }
        }
    }

    // while you look, the glass sometimes does things on its own
    private void mirrorEvent(MinecraftServer server, ServerPlayer player, String name) {
        switch (m.random.nextInt(8)) {
            case 0 -> {
                m.sound(server, name, "minecraft:block.glass.hit");
                m.tell(server, name, "Something taps from the other side.");
            }
            case 1 -> m.figure(server, player, name);
            case 2 -> {
                // a memory of a page you already own
                long owned = m.number("page." + name);
                if (owned > 0) m.tell(server, name, Mimic.LORE[m.random.nextInt((int) Math.min(owned, Mimic.LORE.length))]);
            }
            case 3 -> {
                m.change(name, 5);
                m.tell(server, name, "For a moment you recognise yourself.");
            }
            case 4 -> {
                m.change(name, -5);
                m.tell(server, name, "Your reflection smiles first.");
            }
            case 5 -> m.run(server, "execute at " + name + " run particle minecraft:dust{color:[1.0,0.0,0.0],scale:1.0} "
                    + "^ ^1.6 ^3 0.2 0 0 0 4 force " + name);
            case 6 -> m.noise(server, player, name, "minecraft:entity.player.breath");
            default -> {
            }
        }
    }
}
