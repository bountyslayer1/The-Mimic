package mimic;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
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
        int sleeping, using, inView;
        ItemStack drink = ItemStack.EMPTY;
    }

    private final Map<String, Haunt> haunts = new HashMap<>();
    private final Properties data = new Properties();
    private final Path file = FabricLoader.getInstance().getConfigDir().resolve("mimic.properties");
    private final Random random = new Random();
    private long ticks;
    private Vec3 spot;          // where the one Mimic stands, or null
    private String target;      // whose face it is wearing
    private int age, stared;
    private boolean bold;       // this time it walks closer while watched
    private final Map<String, String> lastSaid = new HashMap<>();
    private final List<Object[]> actions = new ArrayList<>();
    // hallucinations waiting to disappear: {tick, command}
    private final List<Object[]> later = new ArrayList<>();

    private static final String[] LORE = {
        "The first miners cut mirrors from deep stone.",
        "One mirror did not show the room behind them.",
        "It showed a room where they were already gone.",
        "The thing inside had no face. It asked to borrow one.",
        "A miner named Orrin said yes, as a joke.",
        "Orrin went home. So did Orrin.",
        "His wife set two bowls and could not say why.",
        "The second Orrin was a little taller.",
        "Its hands were dark, as if still holding the deep.",
        "It learned his walk by walking behind him.",
        "It learned his voice by listening at the door.",
        "It never learned to blink at the right time.",
        "They lit every lamp. It would not cross the light.",
        "They broke the mirror. That was the mistake.",
        "Every shard holds a whole Mimic. There is only one mind.",
        "It hides in chests. It was born in a closed place.",
        "If a chest breathes, it has been waiting for you.",
        "It does not want to kill you. It wants to be you.",
        "A person has room for one self. It pushes.",
        "Sleep is where you keep your name.",
        "Warm food reminds your body it is yours.",
        "A dog knows the difference. A cat knows and stays.",
        "Orrin's daughter saw it. She counted its fingers.",
        "She made a mirror from glass and iron to see truly.",
        "She looked into it and saw who had raised her.",
        "She looked again and saw something worse: herself.",
        "Which of them wrote these pages is not recorded.",
        "To bind it, hold the mirror where it stands.",
        "It will show you your face. Do not look away.",
        "If your hands are dark when you read this, run.",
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
            spot = null;
            actions.clear();
            ticks = 0;
            try (Reader in = Files.newBufferedReader(file)) {
                data.load(in);
            } catch (IOException ignored) {
            }
            data.keySet().removeIf(key -> key.toString().startsWith("peace."));
        });
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) ->
                lastSaid.put(sender.getScoreboardName(), message.signedContent()));
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            run(server, "kill @e[tag=mimic]");
            save();
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            ticks++;
            data.setProperty("clock", String.valueOf(number("clock") + 1));
            data.setProperty("days", String.valueOf(number("clock") / 24000));
            actions.removeIf(task -> {
                if (ticks < (long) task[0]) return false;
                ((Runnable) task[1]).run();
                return true;
            });
            later.removeIf(task -> {
                if (ticks < (long) task[0]) return false;
                run(server, (String) task[1]);
                return true;
            });
            for (ServerPlayer player : server.getPlayerList().getPlayers()) tick(server, player);
            if (spot != null) {
                ServerPlayer hunted = server.getPlayerList().getPlayerByName(target);
                if (hunted == null) vanish(server);
                else stalk(server, hunted);
            }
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
        if (ticks % 20 != 0) return;
        daily(server, player, name);
        comforts(player, name);
        pickUpPages(player, name);
        mirror(server, player, name);

        int sanity = sanity(name);
        String color = sanity > 60 ? "green" : sanity > 30 ? "yellow" : "red";
        run(server, "title " + name + " actionbar {text:\"\\u2766 BRAIN " + "|".repeat(sanity / 5) + "\",color:\"" + color + "\"}");

        // it shows up more often the longer you survive
        int nights = Integer.parseInt(data.getProperty("sleeps." + name, "0"));
        boolean peace = data.containsKey("bound");
        if (!peace && spot == null && (!data.containsKey("first") && isDark(player) || random.nextInt(Math.max(40, 150 - nights * 10)) == 0)) appear(server, player, 18);
        if (random.nextInt(60) == 0) chest(server, player, name);
        if (random.nextInt(90) == 0) door(player);
        if (random.nextInt(300) == 0) copyFriend(server, name);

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
            run(server, "execute at " + name + " run particle minecraft:dust{color:[1.0,0.0,0.0],scale:1.0} "
                    + "^" + (random.nextInt(9) - 4) + " ^2 ^7 0.25 0 0 0 3 force " + name);
            long lost = number("lost." + name) + 1;
            data.setProperty("lost." + name, String.valueOf(lost));
            if (lost == 180) {
                tell(server, name, "ENDING 2: " + name + " goes home. So does " + name + ".");
                jumpscare(server, name);
                run(server, "damage " + name + " 1000 minecraft:magic");
                data.setProperty("sanity." + name, "50");
                data.setProperty("lost." + name, "0");
            }
            run(server, "effect give " + name + " minecraft:weakness 3");
            run(server, "effect give " + name + " minecraft:slowness 3");
        }
    }

    private boolean isDark(ServerPlayer player) {
        return player.level().getMaxLocalRawBrightness(player.blockPosition()) <= 7;
    }

    // it wears one player's skin, and looks worse the longer you have known it
    private void appear(MinecraftServer server, ServerPlayer player, double distance) {
        BlockPos dark = darkSpot(player, distance);
        if (dark == null) return;
        data.setProperty("first", "yes");
        spot = new Vec3(dark.getX() + 0.5, dark.getY(), dark.getZ() + 0.5);
        target = player.getScoreboardName();
        age = 0;
        stared = 0;
        bold = random.nextInt(4) == 0;
        run(server, "kill @e[tag=mimic]");
        run(server, "execute at " + target + " run summon minecraft:mannequin " + spot.x + " " + spot.y + " " + spot.z
                + " {profile:{name:\"" + target + "\"},Invulnerable:1b,NoGravity:1b,Tags:[\"mimic\"]}");
        double scale = 1.08 + Math.min(20, number("days")) * 0.008;
        run(server, "execute as @e[tag=mimic] run attribute @s minecraft:scale base set " + scale);
        // dark fists and feet
        run(server, "item replace entity @e[tag=mimic] armor.feet with minecraft:leather_boots[dyed_color=1052688]");
        if (number("days") >= 3) {
            run(server, "item replace entity @e[tag=mimic] armor.chest with "
                    + "minecraft:leather_chestplate[dyed_color=1052688]");
        }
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

    private void vanish(MinecraftServer server) {
        if (spot == null) return;
        run(server, "execute at @e[tag=mimic] run particle minecraft:smoke ~ ~1 ~ 0.3 0.6 0.3 0.02 40");
        run(server, "kill @e[tag=mimic]");
        dropPage(server);
        spot = null;
    }

    private void stalk(MinecraftServer server, ServerPlayer player) {
        String name = player.getScoreboardName();
        Haunt h = haunts.get(name);
        if (h == null) return;
        age++;
        Vec3 to = spot.add(0, 1.5, 0).subtract(player.getEyePosition());
        double distance = to.length();
        boolean looking = distance < 40 && player.getLookAngle().dot(to.normalize()) > 0.92;
        // light is the one thing it cannot bear
        if (ticks % 5 == 0 && player.level().getMaxLocalRawBrightness(BlockPos.containing(spot)) > 9) {
            vanish(server);
            return;
        }
        if (looking) {
            h.inView++;
            if (++stared % 20 == 0) change(name, -4);
            // freeze, then gone half a second later
            if (!bold && stared >= 10) {
                if (random.nextInt(4) == 0) jumpscare(server, name);
                vanish(server);
                return;
            }
            if (bold && stared >= 40) {
                jumpscare(server, name);
                vanish(server);
                return;
            }
        }
        // walk toward you when unseen (or when bold), faster than a sprint
        if ((!looking || bold && stared < 20) && distance > 2) {
            Vec3 step = player.position().subtract(spot).normalize().scale(looking ? 0.12 : 0.3);
            Vec3 next = spot.add(step.x, 0, step.z);
            BlockPos feet = BlockPos.containing(next);
            if (!player.level().getBlockState(feet).isAir()) feet = feet.above();
            else if (player.level().getBlockState(feet.below()).isAir()) feet = feet.below();
            // walls and shut doors stop it
            if (player.level().getBlockState(feet).isAir() && player.level().getBlockState(feet.above()).isAir()) {
                spot = new Vec3(next.x, feet.getY(), next.z);
                run(server, "tp @e[tag=mimic] " + spot.x + " " + spot.y + " " + spot.z);
            }
        }
        if (ticks % 10 == 0) {
            run(server, "execute as @e[tag=mimic] at @s run tp @s ~ ~ ~ facing entity " + name);
            run(server, "execute as @e[tag=mimic] run data merge entity @s {pose:\""
                    + (player.isShiftKeyDown() ? "crouching" : "standing") + "\"}");
        }
        int beat = distance < 6 ? 10 : distance < 12 ? 20 : 40;
        if (ticks % beat == 0) sound(server, name, "minecraft:entity.warden.heartbeat");
        if (ticks % 100 == 0) sound(server, name, "minecraft:entity.allay.ambient_without_item");
        if (distance <= 2.2) {
            change(name, -20);
            jumpscare(server, name);
            run(server, "damage " + name + " 6 minecraft:magic");
            vanish(server);
        } else if (age > 900) {
            vanish(server);
        } else if (!looking && distance > 30) {
            appear(server, player, 14);
        }
    }

    private void jumpscare(MinecraftServer server, String name) {
        run(server, "effect give " + name + " minecraft:darkness 4");
        run(server, "title " + name + " title {text:\"\\u25c9    \\u25c9\",color:\"dark_red\"}");
        sound(server, name, "minecraft:entity.enderman.scream");
    }

    // a chest near you may be where it was waiting
    private void chest(MinecraftServer server, ServerPlayer player, String name) {
        if (spot != null) return;
        BlockPos c = player.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-4, -2, -4), c.offset(4, 2, 4))) {
            if (!player.level().getBlockState(p).is(Blocks.CHEST)) continue;
            run(server, "execute at " + name + " run playsound minecraft:block.chest.open hostile " + name + " "
                    + p.getX() + " " + p.getY() + " " + p.getZ());
            change(name, -5);
            appear(server, player, 6);
            return;
        }
    }

    // a door swings open, then shuts before anything can get in
    private void door(ServerPlayer player) {
        BlockPos c = player.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-6, -1, -6), c.offset(6, 1, 6))) {
            BlockState state = player.level().getBlockState(p);
            if (!(state.getBlock() instanceof DoorBlock) || state.getValue(DoorBlock.OPEN)) continue;
            BlockPos at = p.immutable();
            var level = player.level();
            level.setBlockAndUpdate(at, state.setValue(DoorBlock.OPEN, true));
            actions.add(new Object[] {ticks + 8, (Runnable) () -> {
                BlockState now = level.getBlockState(at);
                if (now.getBlock() instanceof DoorBlock) level.setBlockAndUpdate(at, now.setValue(DoorBlock.OPEN, false));
            }});
            return;
        }
    }

    // your friend says something they already said
    private void copyFriend(MinecraftServer server, String name) {
        for (Map.Entry<String, String> said : lastSaid.entrySet()) {
            if (said.getKey().equals(name)) continue;
            String clean = said.getValue().replace("\\", "").replace("\"", "");
            tell(server, name, "<" + said.getKey() + "> " + clean);
            return;
        }
    }

    // pages lie where it vanished until someone picks them up
    private void dropPage(MinecraftServer server) {
        int next = (int) number("page." + target) + 1;
        if (next > LORE.length) return;
        run(server, "kill @e[tag=mimic_page]");
        run(server, "execute at " + target + " run summon minecraft:item " + spot.x + " " + (spot.y + 0.5) + " " + spot.z
                + " {Tags:[\"mimic_page\"],Age:-32768s,Item:{id:\"minecraft:written_book\",count:1,components:{"
                + "\"minecraft:written_book_content\":{title:\"Torn Page " + next + "\",author:\"Unknown\",pages:[\""
                + LORE[next - 1] + "\"]}}}}");
    }

    private void pickUpPages(ServerPlayer player, String name) {
        String wanted = "Torn Page " + (number("page." + name) + 1);
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            if (player.getInventory().getItem(i).getHoverName().getString().equals(wanted)) {
                data.setProperty("page." + name, String.valueOf(number("page." + name) + 1));
                return;
            }
        }
    }

    // the True Mirror: see yourself, and bind it once you know enough
    private void mirror(MinecraftServer server, ServerPlayer player, String name) {
        if (!player.getMainHandItem().getHoverName().getString().equals("True Mirror")) return;
        long pages = number("page." + name);
        if (spot != null && spot.distanceTo(player.position()) < 8 && pages >= 10) {
            vanish(server);
            data.setProperty("bound", "yes");
            run(server, "give " + name + " minecraft:totem_of_undying");
            tell(server, name, "ENDING 1: The face in the glass is yours. It stays in the glass.");
            return;
        }
        if (ticks % 100 != 0) return;
        String[] seen = {"Your reflection looks fine.", "Your reflection is a little late.",
            "Your reflection is taller than you.", "Your reflection's hands are dark.", "There is no reflection. Only it."};
        tell(server, name, seen[Math.min(4, (100 - sanity(name)) / 20)]);
        run(server, "effect give @e[tag=mimic] minecraft:glowing 3");
        if (random.nextInt(4) == 0) jumpscare(server, name);
    }

    // +10 sanity each Minecraft day; difficulty sets where you start
    private void daily(MinecraftServer server, ServerPlayer player, String name) {
        if (data.getProperty("sanity." + name) == null) {
            int difficulty = player.level().getDifficulty().ordinal();
            data.setProperty("sanity." + name, String.valueOf(difficulty >= 3 ? 70 : difficulty == 2 ? 85 : 100));
        }
        long today = number("days");
        if (number("day." + name) < today) {
            data.setProperty("day." + name, String.valueOf(today));
            change(name, 10);
        }
    }

    // campfires, pets and a lit base help; darkness and big monsters hurt
    private void comforts(ServerPlayer player, String name) {
        if (ticks % 200 != 0) return;
        int amount = 0;
        BlockPos c = player.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-4, -2, -4), c.offset(4, 2, 4))) {
            if (player.level().getBlockState(p).is(Blocks.CAMPFIRE)) {
                amount += 2;
                break;
            }
        }
        if (!player.level().getEntitiesOfClass(TamableAnimal.class, player.getBoundingBox().inflate(6),
                TamableAnimal::isTame).isEmpty()) amount += 1;
        if (player.level().getMaxLocalRawBrightness(c) <= 4) amount -= 2;
        for (Monster monster : player.level().getEntitiesOfClass(Monster.class, player.getBoundingBox().inflate(10))) {
            if (monster.getMaxHealth() >= 40) {
                amount -= 5;
                break;
            }
        }
        change(name, amount);
    }

    private long number(String key) {
        return Long.parseLong(data.getProperty(key, "0"));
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
            if (gain == 0 && h.drink.getHoverName().getString().length() > 0) {
                if (h.drink.is(Items.BREAD) || h.drink.is(Items.COOKED_BEEF) || h.drink.is(Items.COOKED_PORKCHOP)
                        || h.drink.is(Items.COOKED_CHICKEN) || h.drink.is(Items.BAKED_POTATO)) gain = 5;
                else if (h.drink.is(Items.GOLDEN_APPLE) || h.drink.is(Items.GOLDEN_CARROT)) gain = 15;
            }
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
                vanish(server);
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
