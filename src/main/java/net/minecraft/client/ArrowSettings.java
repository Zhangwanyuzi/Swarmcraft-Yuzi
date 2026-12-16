package net.minecraft.client;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * 鎺у埗鍙伴噷鐨勫紑鍏充笌婊戝姩鏉°€? *
 * <p>榛樿鍊硷細鎸囬拡鍏炽€佹樉绀哄浘鏍囥€佸垱閫犲紡銆佷笉鎺夎惤銆佹嬀鍙栧崐寰?20銆? * 鎵€鏈夎缃兘鎸佷箙鍖栧埌 {@code config/mcp-arrow.properties}锛岄噸寮€娓告垙涓嶄細涓€? *
 * <p>鎸栨帢妯″紡鍜岀牬鍧忔帀钀芥槸鏈嶅姟绔涓猴紝鏀瑰姩鍚庨€氳繃 {@code /arrowset} 鍚屾杩囧幓锛? * 鏄惁鏄剧ず鎼哄甫鐗╁搧鏄函瀹㈡埛绔〃鐜般€? */
public final class ArrowSettings {
    /** 铚傜兢鎸囬拡 MOD 鎬诲紑鍏筹紙鎺у埗鍙扮涓€涓寜閽級锛氬叧闂悗鎵€鏈夌澶存秷澶变笖瀹屽叏涓嶅伐浣溿€?*/
    public static boolean modEnabled = true;
    /** 鎷栧熬寮€鍏炽€?*/
    public static boolean trailEnabled = true;
    /** 澶ф寚閽堝紑鍏筹紙宸插簾寮冿紝淇濈暀瀛楁鍏煎鏃ч厤缃枃浠讹級銆?*/
    public static boolean arrowEnabled = false;
    /** 绠ご宸︿笅瑙掓槸鍚︽樉绀烘惡甯︾殑鐗╁搧璐村浘銆?*/
    public static boolean showCarriedItem = true;
    /** true = 鐢熷瓨寮忔參鎱㈡寲锛堥€熷害鍙栧喅浜庢惡甯﹀伐鍏凤級锛宖alse = 鍒涢€犲紡鐩存帴鐮村潖銆?*/
    public static boolean survivalMining = false;
    /** 鐮村潖鍚庢槸鍚︽帀钀界墿鍝併€?*/
    public static boolean dropItems = false;
    /** 鎷惧彇鍗婂緞锛? = 鍏抽棴鎷惧彇鍔熻兘锛屾寜 I 鏃犲弽搴旓級銆傝寖鍥?0~120銆?*/
    public static int pickRadius = 20;
    /** 鏀诲嚮鍗婂緞锛? = 鍏抽棴鏀诲嚮鍔熻兘锛屾寜 O 鏃犲弽搴旓級銆傝寖鍥?0~120銆?*/
    public static int attackRadius = 20;
    /** 宸ョ▼5锛氶槻寰℃ā寮忓崐寰勶紙0 = 鍏抽棴鑷姩鏀诲嚮锛夈€傝寖鍥?0~50銆?*/
    public static int defenseRadius = 30;
    /** 宸ョ▼5 鏀诲嚮鐩爣绫诲瀷锛? = 鍏ㄩ儴鐢熺墿锛堝惈鐜╁锛夈€? = 闄ょ帺瀹跺鐨勬墍鏈夌敓鐗┿€? = 鍙墦鏁屽鐢熺墿銆?*/
    public static int targetMode = 2;
    /** 宸ョ▼5 钃濈澶存暟閲忥細0 = 鍏抽棴鎸栨帢銆傝寖鍥?0~50銆?*/
    public static int minerCount = 8;
    /** 绾㈣壊鏀诲嚮绠ご鏁伴噺锛? = 涓嶇敓鎴愩€傝寖鍥?0~50銆?*/
    public static int attackCount = 4;
    /** 宸ョ▼5 鐮村潖妯″紡锛? = 鍏抽棴锛堝彧鏀剧疆锛夈€? = 寮€鍚紙閬靛畧榛戝悕鍗曪級銆? = 鏆村姏锛堟棤瑙嗛粦鍚嶅崟锛夈€?*/
    public static int minerMode = 1;
    /** 鑷姩鎼ˉ寮€鍏筹細鐜╁鑴氫笅鍓嶆柟鍑虹幇娣卞潙鏃讹紝鏈€杩戠殑钃濈澶磋浆涓洪摵璺€?*/
    public static boolean autoBridge = true;
    /** 宸ョ▼6锛氱豢鑹蹭氦浜?鏀堕泦绠ご鏁伴噺锛?~100锛夈€?*/
    public static int greenCount = 4;
    /** 铚傜兢妯″紡锛? = 鑷敱妯″紡锛堢湅鍝寲鍝級锛? = 鍗忓姪鐢熷瓨妯″紡锛堟寜浣?Z 鎵嶇湅鍝寲鍝紝鍚﹀垯璺戝彂鑲茶矾绾匡級銆?*/
    public static int swarmMode = 0;
    /** 鍗忓姪鐢熷瓨妯″紡鐨勫彂鑲茶繘搴︼紙0~7 = 褰撳墠閲岀▼纰戜笅鏍囷級銆?*/
    public static int devProgress = 0;
    /** 铚傜兢鎸栨帢鎵弿鍗婂緞锛?~150 鏍硷級銆?*/
    public static int minerRadius = 50;
    /**
     * 鐭跨煶浼樺厛绾у垎鏁帮細blockId 鈫?鍒嗘暟銆?     * 0 = 缁濆涓嶆寲锛? = 鍜屾偿鍦熷悓绾э紙鐩潃鎵嶆寲锛夛紝2+ = 鍒嗘暟瓒婇珮瓒婁紭鍏堛€?     */
    public static final java.util.Map<String, Integer> oreScores = new java.util.LinkedHashMap<>();
    /** 绂佹鎸栨帢榛戝悕鍗曪紙闄ら潪寮€鍚毚鍔涙ā寮忥級銆?*/
    public static final java.util.Set<String> blacklist = new java.util.LinkedHashSet<>();

    private static final int MAX_PICK_RADIUS = 120;
    private static final int MAX_ATTACK_RADIUS = 120;
    private static final int MAX_DEFENSE_RADIUS = 50;
    private static final int MAX_MINER_COUNT = 50;
    private static final int MAX_MINER_RADIUS = 150;
    /** 榛樿榛戝悕鍗曪細瀹瑰櫒銆佸伐浣滅珯銆佺‖楠ㄥご銆?*/
    private static final String[] DEFAULT_BLACKLIST = {
            "minecraft:crafting_table", "minecraft:enchanting_table",
            "minecraft:anvil", "minecraft:chipped_anvil", "minecraft:damaged_anvil",
            "minecraft:brewing_stand", "minecraft:chest", "minecraft:trapped_chest",
            "minecraft:barrel", "minecraft:furnace", "minecraft:blast_furnace",
            "minecraft:smoker", "minecraft:hopper", "minecraft:dispenser",
            "minecraft:dropper", "minecraft:beacon", "minecraft:jukebox",
            "minecraft:lodestone", "minecraft:respawn_anchor",
            "minecraft:end_portal_frame", "minecraft:obsidian", "minecraft:crying_obsidian",
            "minecraft:spawner", "minecraft:shulker_box", "minecraft:ender_chest"
    };

    /** 榛樿鍙備笌鐧藉悕鍗曠殑鐭跨煶锛堥『搴忓嵆鑿滃崟閲岀殑鏄剧ず椤哄簭锛夈€?*/
    private static final String[] DEFAULT_ORES = {
            "minecraft:coal_ore", "minecraft:deepslate_coal_ore",
            "minecraft:iron_ore", "minecraft:deepslate_iron_ore",
            "minecraft:copper_ore", "minecraft:deepslate_copper_ore",
            "minecraft:gold_ore", "minecraft:deepslate_gold_ore",
            "minecraft:redstone_ore", "minecraft:deepslate_redstone_ore",
            "minecraft:lapis_ore", "minecraft:deepslate_lapis_ore",
            "minecraft:diamond_ore", "minecraft:deepslate_diamond_ore",
            "minecraft:emerald_ore", "minecraft:deepslate_emerald_ore",
            "minecraft:nether_gold_ore", "minecraft:nether_quartz_ore",
            "minecraft:ancient_debris"
    };
    private static Path configPath;
    private static boolean loaded;

    private ArrowSettings() {
    }

    /** 瀹㈡埛绔惎鍔ㄥ悗璋冪敤涓€娆★紝璇诲洖涓婃淇濆瓨鐨勮缃€?*/
    public static void load(Path gameDirectory) {
        configPath = gameDirectory.resolve("config").resolve("mcp-arrow.properties");
        if (loaded) {
            return;
        }

        loaded = true;
        if (!Files.isRegularFile(configPath)) {
            return;
        }

        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(configPath)) {
            properties.load(in);
        } catch (IOException ignored) {
            return;
        }

        modEnabled = Boolean.parseBoolean(properties.getProperty("modEnabled", String.valueOf(modEnabled)));
        trailEnabled = Boolean.parseBoolean(properties.getProperty("trailEnabled", String.valueOf(trailEnabled)));
        arrowEnabled = Boolean.parseBoolean(properties.getProperty("arrowEnabled", String.valueOf(arrowEnabled)));
        showCarriedItem = Boolean.parseBoolean(properties.getProperty("showCarriedItem", String.valueOf(showCarriedItem)));
        survivalMining = Boolean.parseBoolean(properties.getProperty("survivalMining", String.valueOf(survivalMining)));
        dropItems = Boolean.parseBoolean(properties.getProperty("dropItems", String.valueOf(dropItems)));
        pickRadius = clampRadius(parseInt(properties.getProperty("pickRadius"), pickRadius));
        attackRadius = clampAttackRadius(parseInt(properties.getProperty("attackRadius"), attackRadius));
        defenseRadius = clampDefenseRadius(parseInt(properties.getProperty("defenseRadius"), defenseRadius));
        targetMode = Math.max(0, Math.min(2, parseInt(properties.getProperty("targetMode"), targetMode)));
        minerCount = Math.max(0, Math.min(MAX_MINER_COUNT, parseInt(properties.getProperty("minerCount"), minerCount)));
        attackCount = Math.max(0, Math.min(MAX_MINER_COUNT, parseInt(properties.getProperty("attackCount"), attackCount)));
        minerMode = Math.max(0, Math.min(2, parseInt(properties.getProperty("minerMode"), minerMode)));
        autoBridge = Boolean.parseBoolean(properties.getProperty("autoBridge", String.valueOf(autoBridge)));
        greenCount = Math.max(0, Math.min(100, parseInt(properties.getProperty("greenCount"), greenCount)));
        swarmMode = Math.max(0, Math.min(1, parseInt(properties.getProperty("swarmMode"), swarmMode)));
        devProgress = Math.max(0, Math.min(7, parseInt(properties.getProperty("devProgress"), devProgress)));
        minerRadius = Math.max(0, Math.min(MAX_MINER_RADIUS, parseInt(properties.getProperty("minerRadius"), minerRadius)));
        for (String ore : DEFAULT_ORES) {
            oreScores.put(ore, parseInt(properties.getProperty("ore." + ore), 2));
        }

        blacklist.clear();
        String rawBlacklist = properties.getProperty("blacklist", "");
        if (rawBlacklist.isEmpty()) {
            java.util.Collections.addAll(blacklist, DEFAULT_BLACKLIST);
        } else {
            for (String part : rawBlacklist.split(",")) {
                if (!part.isBlank()) {
                    blacklist.add(part.trim());
                }
            }
        }
        CursorArrow.applyLoadedEnabled(arrowEnabled);
    }

    /** 浠讳綍璁剧疆鍙樺寲鍚庤皟鐢紝绔嬪埢钀界洏銆?*/
    public static void save() {
        if (configPath == null) {
            return;
        }

        Properties properties = new Properties();
        properties.setProperty("arrowEnabled", String.valueOf(arrowEnabled));
        properties.setProperty("showCarriedItem", String.valueOf(showCarriedItem));
        properties.setProperty("survivalMining", String.valueOf(survivalMining));
        properties.setProperty("dropItems", String.valueOf(dropItems));
        properties.setProperty("pickRadius", String.valueOf(pickRadius));
        properties.setProperty("attackRadius", String.valueOf(attackRadius));
        properties.setProperty("modEnabled", String.valueOf(modEnabled));
        properties.setProperty("trailEnabled", String.valueOf(trailEnabled));
        properties.setProperty("defenseRadius", String.valueOf(defenseRadius));
        properties.setProperty("targetMode", String.valueOf(targetMode));
        properties.setProperty("minerCount", String.valueOf(minerCount));
        properties.setProperty("attackCount", String.valueOf(attackCount));
        properties.setProperty("minerMode", String.valueOf(minerMode));
        properties.setProperty("autoBridge", String.valueOf(autoBridge));
        properties.setProperty("greenCount", String.valueOf(greenCount));
        properties.setProperty("swarmMode", String.valueOf(swarmMode));
        properties.setProperty("devProgress", String.valueOf(devProgress));
        properties.setProperty("minerRadius", String.valueOf(minerRadius));
        properties.setProperty("blacklist", String.join(",", blacklist));
        for (java.util.Map.Entry<String, Integer> entry : oreScores.entrySet()) {
            properties.setProperty("ore." + entry.getKey(), String.valueOf(entry.getValue()));
        }

        try {
            Files.createDirectories(configPath.getParent());
            try (OutputStream out = Files.newOutputStream(configPath)) {
                properties.store(out, "MCP swarmcraft console settings");
            }
        } catch (IOException ignored) {
        }
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value.trim());
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    public static int clampRadius(int radius) {
        return Math.max(0, Math.min(MAX_PICK_RADIUS, radius));
    }

    public static int maxPickRadius() {
        return MAX_PICK_RADIUS;
    }

    public static int clampAttackRadius(int radius) {
        return Math.max(0, Math.min(MAX_ATTACK_RADIUS, radius));
    }

    public static int maxAttackRadius() {
        return MAX_ATTACK_RADIUS;
    }

    public static int clampDefenseRadius(int radius) {
        return Math.max(0, Math.min(MAX_DEFENSE_RADIUS, radius));
    }

    public static int maxDefenseRadius() {
        return MAX_DEFENSE_RADIUS;
    }

    public static String[] defaultBlacklist() {
        return DEFAULT_BLACKLIST.clone();
    }

    public static boolean isBlacklisted(String blockId) {
        return blacklist.contains(blockId);
    }

    public static int maxMinerRadius() {
        return MAX_MINER_RADIUS;
    }

    public static String[] defaultOres() {
        return DEFAULT_ORES.clone();
    }

    /** 鏌愪釜鏂瑰潡鐨勬寲鎺樹紭鍏堢骇锛涗笉鍦ㄧ櫧鍚嶅崟閲岃繑鍥?-1銆?*/
    public static int oreScore(String blockId) {
        Integer score = oreScores.get(blockId);
        return score == null ? -1 : score;
    }

    public static int maxMinerCount() {
        return MAX_MINER_COUNT;
    }

    /** 钃濈澶存槸鍚﹀共娲伙紙鏁伴噺 > 0 涓旂牬鍧忔ā寮忎笉鏄?鍏抽棴"锛夈€?*/
    public static boolean minerActive() {
        return minerCount > 0 && minerMode > 0;
    }

    /** 鏆村姏妯″紡锛氭棤瑙嗙櫧鍚嶅崟/榛戝悕鍗曘€?*/
    public static boolean minerBrutal() {
        return minerMode >= 2;
    }

    /** 鏄惁澶勪簬銆岃渹缇ゅ崗鍔╃敓瀛樻ā寮忋€嶃€?*/
    public static boolean isSurvival() {
        return swarmMode == 1;
    }

    public static boolean defenseEnabled() {
        return defenseRadius > 0;
    }

    public static boolean attackEnabled() {
        return attackRadius > 0;
    }

    public static boolean pickEnabled() {
        return pickRadius > 0;
    }

    private static java.util.UUID syncedFor;

    /**
     * 姣忔杩涘叆涓栫晫锛堟垨鎹汉锛夋椂鎶婃湇鍔＄闇€瑕佺殑璁剧疆鍚屾涓€娆°€?     * 璁剧疆鏄寔涔呭寲鐨勶紝鍏夎鍥炴湰鍦版枃浠朵笉澶熲€斺€旀湇鍔＄閭ｄ唤涔熻瀵归綈锛屽惁鍒欎細鍑虹幇
     * "鎺у埗鍙版樉绀虹敓瀛樺紡銆佸疄闄呭嵈鐬棿鐮村潖"銆?     */
    public static void syncIfNeeded(LocalPlayer player) {
        if (player == null || player.connection == null) {
            syncedFor = null;
            return;
        }

        java.util.UUID id = player.getUUID();
        if (id.equals(syncedFor)) {
            return;
        }

        syncedFor = id;
        syncToServer(player);
    }
    /** 鎶婃湇鍔＄涔熼渶瑕佺煡閬撶殑璁剧疆鎺ㄨ繃鍘汇€?*/
    public static void syncToServer(LocalPlayer player) {
        if (player == null || player.connection == null) {
            return;
        }

        player.connection.sendCommand("arrowset mining " + (survivalMining ? "survival" : "creative"));
        player.connection.sendCommand("arrowset drops " + (dropItems ? "on" : "off"));
    }

    public static ItemStack carriedOrEmpty(ItemStack stack) {
        return stack == null ? ItemStack.EMPTY : stack;
    }
}
