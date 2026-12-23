package mimic;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public class Mimic implements ModInitializer {
    // what each player is going through right now
    private static class Haunt {
        Vec3 spot;          // where their copy stands, or null
        int age, watched, sleeping, using;
        ItemStack drink = ItemStack.EMPTY;
    }

    private final Map<String, Haunt> haunts = new HashMap<>();
    private final Properties data = new Properties();
    private final Path file = FabricLoader.getInstance().getConfigDir().resolve("mimic.properties");
    private final Random random = new Random();
    private long ticks;
    // hallucinations waiting to disappear: {tick, command}
    private final List<Object[]> later = new ArrayList<>();

    private static final String[] LORE = {
        "The first miners carved mirrors from deep stone. Something looked back and learned their faces.",
        "It hides in chests because people open them without fear.",
        "It copies your skin first. Then your walk. It never gets the eyes right.",
        "My brother came home today. My brother has been dead a week.",
        "It cannot bear being crept up on. Approach it quietly and it flees.",
        "Warm food reminds you who you are. Sleep reminds you best.",
        "If you find this page in your own handwriting, do not go home."
    };
    private static final String[] WHISPERS = {
        "I wore it better.", "Did you close your door?", "Which one of us is reading this?",
        "Your bed is still warm.", "Turn around.", "I opened your chest."
    };

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            data.clear();
            haunts.clear();
            ticks = 0;
            try (Reader in = Files.newBufferedReader(file)) {
                data.load(in);
            } catch (IOException ignored) {
            }
            data.keySet().removeIf(key -> key.toString().startsWith("peace."));
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            run(server, "kill @e[tag=mimic]");
            save();
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            ticks++;
            later.removeIf(task -> {
                if (ticks < (long) task[0]) return false;
                run(server, (String) task[1]);
                return true;
            });
            for (ServerPlayer player : server.getPlayerList().getPlayers()) tick(server, player);
            if (ticks % 1200 == 0) save();
        });
    }

    private void tick(MinecraftServer server, ServerPlayer player) {
        String name = player.getScoreboardName();
        Haunt h = haunts.computeIfAbsent(name, key -> new Haunt());
        if (data.getProperty("seen." + name) == null) {
            data.setProperty("seen." + name, "yes");
            page(server, name);
        }
        drinking(server, player, name, h);
        sleeping(server, player, name, h);
        if (h.spot != null) stalk(server, player, name, h);
        if (ticks % 20 != 0) return;

        int sanity = sanity(name);
        String color = sanity > 60 ? "green" : sanity > 30 ? "yellow" : "red";
        run(server, "title " + name + " actionbar {text:\"Sanity " + sanity + "%\",color:\"" + color + "\"}");

        // it shows up more often the longer you survive
        int nights = Integer.parseInt(data.getProperty("sleeps." + name, "0"));
        boolean peace = ticks < Long.parseLong(data.getProperty("peace." + name, "0"));
        if (!peace && h.spot == null && random.nextInt(Math.max(40, 150 - nights * 10)) == 0) appear(server, player, name, h, 18);
        if (random.nextInt(60) == 0) chest(server, player, name, h);

        if (sanity < 70 && random.nextInt(40) == 0) sound(server, name, "minecraft:ambient.cave");
        if (sanity < 50 && random.nextInt(30) == 0) {
            tell(server, name, "<" + name + "> " + WHISPERS[random.nextInt(WHISPERS.length)]);
        }
        if (sanity < 30 && random.nextInt(20) == 0) {
            run(server, "effect give " + name + " minecraft:darkness 6");
            sound(server, name, "minecraft:entity.warden.heartbeat");
        }
        if (sanity < 15 && random.nextInt(20) == 0) {
            run(server, "effect give " + name + " minecraft:nausea 8");
            sound(server, name, "minecraft:entity.player.hurt");
        }
        if (sanity <= 15) hallucinate(server, player, name);
        if (player.level().getMaxLocalRawBrightness(player.blockPosition()) <= 4 && random.nextInt(25) == 0) {
            eerie(server, player, name);
        }
        if (sanity == 0) {
            run(server, "effect give " + name + " minecraft:weakness 3");
            run(server, "effect give " + name + " minecraft:slowness 3");
        }
    }

    // spawn a copy wearing the player's skin, slightly too tall
    private void appear(MinecraftServer server, ServerPlayer player, String name, Haunt h, double distance) {
        BlockPos dark = darkSpot(player, distance);
        if (dark == null) return;
        double x = dark.getX() + 0.5;
        double y = dark.getY();
        double z = dark.getZ() + 0.5;
        h.spot = new Vec3(x, y, z);
        h.age = 0;
        h.watched = 0;
        run(server, "kill @e[tag=mimic_" + name + "]");
        run(server, "execute at " + name + " run summon minecraft:mannequin " + x + " " + y + " " + z
                + " {profile:{name:\"" + name + "\"},Invulnerable:1b,NoGravity:1b,Tags:[\"mimic\",\"mimic_" + name + "\"]}");
        run(server, "execute as @e[tag=mimic_" + name + "] run attribute @s minecraft:scale base set 1.08");
    }

    // a place to stand: air to fit in, ground below, and little light
    private BlockPos darkSpot(ServerPlayer player, double distance) {
        for (int attempt = 0; attempt < 40; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2;
            BlockPos base = BlockPos.containing(player.getX() + Math.cos(angle) * distance, player.getY(),
                    player.getZ() + Math.sin(angle) * distance);
            for (int dy = 4; dy >= -4; dy--) {
                BlockPos p = base.above(dy);
                if (player.level().getBlockState(p).isAir() && player.level().getBlockState(p.above()).isAir()
                        && !player.level().getBlockState(p.below()).isAir()
                        && player.level().getMaxLocalRawBrightness(p) <= 7) {
                    return p;
                }
            }
        }
        return null;
    }

    private static final String[] VOICES = {
        "...%s...", "%s, come down here.", "It's me. It's you. Open up.", "Why did you leave me in the chest?",
        "Don't sleep. I'm not finished.", "Behind the wall, %s.", "You blinked.", "Give me back my face.",
        "Mom says dinner is ready.", "That torch won't last."
    };
    private static final String[] NOISES = {
        "minecraft:block.wooden_door.open", "minecraft:block.wooden_door.close", "minecraft:block.chest.close",
        "minecraft:entity.zombie.attack_wooden_door", "minecraft:block.stone.step", "minecraft:block.gravel.step",
        "minecraft:entity.ghast.ambient", "minecraft:entity.enderman.stare", "minecraft:entity.creeper.primed",
        "minecraft:ambient.soul_sand_valley.mood", "minecraft:entity.player.breath", "minecraft:block.glass.break"
    };

    // a sound from somewhere close but never where you are looking
    private void noise(MinecraftServer server, ServerPlayer player, String name, String sound) {
        Vec3 back = player.getLookAngle().scale(-4).add(player.position());
        run(server, "execute at " + name + " run playsound " + sound + " hostile " + name + " "
                + back.x + " " + back.y + " " + back.z + " 1 0.7");
    }

    // things that happen to anyone standing in the dark
    private void eerie(MinecraftServer server, ServerPlayer player, String name) {
        switch (random.nextInt(5)) {
            case 0 -> {
                // footsteps coming closer
                for (int i = 0; i < 6; i++) {
                    later.add(new Object[] {ticks + i * 9L, "execute at " + name + " run playsound "
                            + "minecraft:block.wood.step hostile " + name + " ^ ^ ^-" + (7 - i)});
                }
            }
            case 1 -> {
                // three knocks
                for (int i = 0; i < 3; i++) {
                    later.add(new Object[] {ticks + i * 14L, "execute at " + name + " run playsound "
                            + "minecraft:entity.zombie.attack_wooden_door hostile " + name + " ~ ~ ~ 0.4 0.6"});
                }
            }
            case 2 -> flicker(server, player, name);
            case 3 -> noise(server, player, name, NOISES[random.nextInt(NOISES.length)]);
            default -> run(server, "execute at " + name + " run particle minecraft:dust{color:[0.6,0.0,0.0],scale:1.5} "
                    + "^ ^1.6 ^-2 0.12 0 0 0 4 force " + name);
        }
    }

    private void flicker(MinecraftServer server, ServerPlayer player, String name) {
        BlockPos c = player.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-7, -3, -7), c.offset(7, 3, 7))) {
            if (!player.level().getBlockState(p).is(Blocks.TORCH)) continue;
            String at = "execute at " + name + " run setblock " + p.getX() + " " + p.getY() + " " + p.getZ();
            run(server, at + " minecraft:air");
            later.add(new Object[] {ticks + 30, at + " minecraft:torch"});
            return;
        }
    }

    // at 15% and under your mind starts inventing things
    private void hallucinate(MinecraftServer server, ServerPlayer player, String name) {
        if (random.nextInt(4) == 0) {
            tell(server, name, VOICES[random.nextInt(VOICES.length)].replace("%s", name));
            noise(server, player, name, "minecraft:entity.villager.ambient");
        }
        if (random.nextInt(5) == 0) figure(server, player, name);
        if (random.nextInt(6) == 0) phantomBlocks(server, player, name);
        if (random.nextInt(10) == 0) crowd(server, player, name);
        if (random.nextInt(8) == 0) noise(server, player, name, NOISES[random.nextInt(NOISES.length)]);
        if (random.nextInt(25) == 0) {
            tell(server, name, name + " joined the game");
        }
        if (random.nextInt(30) == 0) {
            run(server, "title " + name + " title {text:\"WAKE UP\",color:\"dark_red\",obfuscated:false}");
        }
    }

    // a see-through person made of particles that only you can see
    private void figure(MinecraftServer server, ServerPlayer player, String name) {
        BlockPos p = darkSpot(player, 7 + random.nextInt(6));
        if (p == null) return;
        double[][] body = {
            {0, 1.8, 0}, {0, 1.6, 0}, {0, 1.3, 0}, {0, 1.0, 0}, {0, 0.7, 0},
            {0.3, 1.2, 0}, {-0.3, 1.2, 0}, {0.3, 0.9, 0}, {-0.3, 0.9, 0},
            {0.15, 0.35, 0}, {-0.15, 0.35, 0}, {0.15, 0.05, 0}, {-0.15, 0.05, 0}
        };
        for (int wave = 0; wave < 6; wave++) {
            for (double[] part : body) {
                later.add(new Object[] {ticks + wave * 8L, "execute at " + name + " run particle minecraft:white_ash "
                        + (p.getX() + 0.5 + part[0]) + " " + (p.getY() + part[1]) + " " + (p.getZ() + 0.5 + part[2])
                        + " 0.05 0.05 0.05 0 6 force " + name});
            }
        }
    }

    // things that are not there: particles sent to this player only
    private void phantomBlocks(MinecraftServer server, ServerPlayer player, String name) {
        String[] blocks = {"chest", "oak_door", "cobweb", "soul_lantern", "crafting_table", "tnt"};
        BlockPos p = darkSpot(player, 4 + random.nextInt(5));
        if (p == null) return;
        String block = blocks[random.nextInt(blocks.length)];
        for (int wave = 0; wave < 3; wave++) {
            later.add(new Object[] {ticks + wave * 30L, "execute at " + name
                    + " run particle minecraft:block_marker{block_state:\"minecraft:" + block + "\"} "
                    + (p.getX() + 0.5) + " " + (p.getY() + 0.5) + " " + (p.getZ() + 0.5) + " 0 0 0 0 1 force " + name});
        }
    }

    // several figures at once
    private void crowd(MinecraftServer server, ServerPlayer player, String name) {
        for (int i = 0; i < 5; i++) figure(server, player, name);
        noise(server, player, name, "minecraft:entity.warden.heartbeat");
    }

    private void vanish(MinecraftServer server, String name, Haunt h) {
        run(server, "execute at @e[tag=mimic_" + name + "] run particle minecraft:smoke ~ ~1 ~ 0.3 0.6 0.3 0.02 40");
        run(server, "kill @e[tag=mimic_" + name + "]");
        h.spot = null;
    }

    private void stalk(MinecraftServer server, ServerPlayer player, String name, Haunt h) {
        h.age++;
        Vec3 to = h.spot.add(0, 1.5, 0).subtract(player.getEyePosition());
        double distance = to.length();
        boolean looking = distance < 40 && player.getLookAngle().dot(to.normalize()) > 0.92;
        // light drives it away
        if (ticks % 20 == 0 && player.level().getMaxLocalRawBrightness(BlockPos.containing(h.spot)) > 7) {
            vanish(server, name, h);
            return;
        }
        // it always faces you, and copies your crouch a moment late
        if (ticks % 10 == 0) {
            run(server, "execute as @e[tag=mimic_" + name + "] at @s run tp @s ~ ~ ~ facing entity " + name);
            run(server, "execute as @e[tag=mimic_" + name + "] run data merge entity @s {pose:\""
                    + (player.isShiftKeyDown() ? "crouching" : "standing") + "\"}");
        }
        if (looking && ++h.watched % 20 == 0) change(name, -3);
        if (distance < 5 && player.isShiftKeyDown()) {
            vanish(server, name, h);
            change(name, 10);
            tell(server, name, "It fled. Something fell out of its pocket.");
            if (Integer.parseInt(data.getProperty("page." + name, "0")) >= LORE.length) {
                data.setProperty("peace." + name, String.valueOf(ticks + 72000));
                run(server, "give " + name + " minecraft:diamond 5");
                tell(server, name, "You know its story. It will hide from you for a while.");
            }
            page(server, name);
        } else if (distance < 3) {
            vanish(server, name, h);
            change(name, -15);
            run(server, "effect give " + name + " minecraft:blindness 3");
            sound(server, name, "minecraft:entity.enderman.scream");
        } else if (h.age > 600) {
            vanish(server, name, h);
        } else if (!looking && h.age % 200 == 0 && distance > 8) {
            // creep closer while you look away
            appear(server, player, name, h, distance * 0.6);
        }
    }

    // sometimes a nearby chest is not just a chest
    private void chest(MinecraftServer server, ServerPlayer player, String name, Haunt h) {
        BlockPos c = player.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-4, -2, -4), c.offset(4, 2, 4))) {
            if (!player.level().getBlockState(p).is(Blocks.CHEST)) continue;
            String xyz = p.getX() + " " + p.getY() + " " + p.getZ();
            run(server, "execute at " + name + " run playsound minecraft:block.chest.open hostile " + name + " " + xyz);
            tell(server, name, "The chest breathes.");
            change(name, -5);
            appear(server, player, name, h, 6);
            return;
        }
    }

    // water and potions help a little, stew helps more
    private void drinking(MinecraftServer server, ServerPlayer player, String name, Haunt h) {
        if (player.isUsingItem()) {
            h.drink = player.getUseItem().copy();
            h.using++;
            return;
        }
        if (h.using >= 30) {
            int gain = 0;
            if (h.drink.is(Items.POTION)) gain = h.drink.getHoverName().getString().equals("Water Bottle") ? 8 : 15;
            else if (h.drink.is(Items.MUSHROOM_STEW) || h.drink.is(Items.BEETROOT_SOUP)) gain = 20;
            else if (h.drink.is(Items.RABBIT_STEW)) gain = 30;
            else if (h.drink.is(Items.MILK_BUCKET)) gain = 10;
            else if (h.drink.is(Items.SUSPICIOUS_STEW)) gain = random.nextBoolean() ? 45 : -20;
            if (gain != 0) {
                change(name, gain);
                tell(server, name, gain > 0 ? "Your head clears a little." : "The stew tasted like a memory that isn't yours.");
            }
        }
        h.using = 0;
    }

    // only sleep gives everything back
    private void sleeping(MinecraftServer server, ServerPlayer player, String name, Haunt h) {
        if (player.isSleeping()) {
            if (++h.sleeping == 90) {
                data.setProperty("sanity." + name, "100");
                int nights = Integer.parseInt(data.getProperty("sleeps." + name, "0"));
                data.setProperty("sleeps." + name, String.valueOf(nights + 1));
                if (h.spot != null) vanish(server, name, h);
                tell(server, name, "You remember who you are.");
            }
        } else {
            h.sleeping = 0;
        }
    }

    private int sanity(String name) {
        return Integer.parseInt(data.getProperty("sanity." + name, "100"));
    }

    private void change(String name, int amount) {
        data.setProperty("sanity." + name, String.valueOf(Math.max(0, Math.min(100, sanity(name) + amount))));
    }

    // lore pages arrive in order
    private void page(MinecraftServer server, String name) {
        int next = Integer.parseInt(data.getProperty("page." + name, "0"));
        if (next >= LORE.length) return;
        data.setProperty("page." + name, String.valueOf(next + 1));
        run(server, "give " + name + " minecraft:written_book[written_book_content={title:\"Torn Page " + (next + 1)
                + "\",author:\"Unknown\",pages:[\"" + LORE[next] + "\"]}]");
    }

    private void save() {
        try (Writer out = Files.newBufferedWriter(file)) {
            data.store(out, "Mimic save");
        } catch (IOException e) {
            System.out.println("Mimic could not save: " + e);
        }
    }

    private static void tell(MinecraftServer server, String name, String line) {
        run(server, "tellraw " + name + " \"" + line + "\"");
    }

    private static void sound(MinecraftServer server, String name, String sound) {
        run(server, "execute at " + name + " run playsound " + sound + " hostile " + name);
    }

    private static void run(MinecraftServer server, String command) {
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack().withSuppressedOutput(), command);
    }
}
