package com.aurora.addon;

import com.aurora.addon.modules.elytra.elytracollect.ItemFrameSearch;
import com.aurora.addon.modules.elytra.elytracollect.EndShipFinder;
import com.aurora.addon.modules.elytra.elytracollect.LockEnd;
import com.aurora.addon.modules.elytra.elytracollect.Run;
import com.aurora.addon.modules.elytra.elytracollect.LockStart;
import com.aurora.addon.modules.elytra.elytracollect.StowElytra;
import com.aurora.addon.modules.elytra.elytracollect.StoreResupply;
import com.aurora.addon.modules.elytra.elytracollect.WaypointLock;
import com.aurora.addon.modules.elytra.elytracollect.AutoRestart;

import com.aurora.addon.modules.elytra.ElytraRouteCalculate;
import com.aurora.addon.modules.elytra.ElytraCollect;
import com.aurora.addon.modules.elytra.ElytraTravel;
import com.aurora.addon.modules.elytra.ElytraInfiniteFlight;

import com.aurora.addon.modules.production.AttackHelper;
import com.aurora.addon.modules.production.AFKMode;
import com.aurora.addon.modules.production.AutoCircleSlab;
import com.aurora.addon.modules.production.AutoAssembleBox;
import com.aurora.addon.modules.production.AutoRefreshEnchantmentBook;
import com.aurora.addon.modules.production.AutoUpgradeTools;
import com.aurora.addon.modules.production.PearlBot;
import com.aurora.addon.modules.production.AutoMine;
import com.aurora.addon.modules.production.AutoLogin;

import com.aurora.addon.modules.other.BetterDirection;
import com.aurora.addon.modules.other.BetterChat;
import com.aurora.addon.modules.other.EditableChatHistory;
import com.aurora.addon.modules.other.FakeChatFor3C3U;

import com.aurora.addon.modules.combat.PacketMine;
import com.aurora.addon.modules.combat.KillAura;

import com.mojang.logging.LogUtils;
import meteordevelopment.meteorclient.addons.GithubRepo;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.config.Config;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.PostInit;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.text.Text;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;

public class Aurora extends MeteorAddon {
    public static final Logger LOG = LogUtils.getLogger();
    public static final Category CATEGORYELYTRA = new Category("Aurora 鞘翅");
    public static final Category CATEGORYPRODUCTION = new Category("Aurora 生电辅助");
    public static final Category CATEGORYOTHER = new Category("Aurora 其他功能");
    public static final Category CATEGORYCOMBAT = new Category("Aurora 战斗");

    private static List<Module> modulesToHide = new ArrayList<>();

    @Override
    public void onInitialize() {

        LOG.info("Initializing Aurora");
        ChatUtils.registerCustomPrefix("com.aurora.addon", () ->
                Text.literal("[Aurora] ").styled(style -> style.withColor(0x00FFAA))
        );

        AutoRestart autoRestart = new AutoRestart();
        EndShipFinder endShipFinder = new EndShipFinder();
        LockEnd lockEnd = new LockEnd();
        LockStart lockStart = new LockStart();
        Run run = new Run();
        ItemFrameSearch itemFrameSearch = new ItemFrameSearch();
        StoreResupply storeResupply = new StoreResupply();
        StowElytra stowElytra = new StowElytra();
        WaypointLock waypointLock = new WaypointLock();

        Modules.get().add(waypointLock);
        Modules.get().add(endShipFinder);
        Modules.get().add(lockStart);
        Modules.get().add(run);
        Modules.get().add(lockEnd);
        Modules.get().add(itemFrameSearch);
        Modules.get().add(storeResupply);
        Modules.get().add(stowElytra);
        Modules.get().add(autoRestart);

        modulesToHide = List.of(
                autoRestart, endShipFinder, lockStart, run,
                lockEnd, itemFrameSearch, storeResupply, stowElytra, waypointLock
        );

        Modules.get().add(new ElytraCollect());
        Modules.get().add(new ElytraRouteCalculate());
        Modules.get().add(new ElytraInfiniteFlight());
        Modules.get().add(new ElytraTravel());

        Modules.get().add(new AttackHelper());
        Modules.get().add(new AFKMode());
        Modules.get().add(new AutoCircleSlab());
        Modules.get().add(new AutoAssembleBox());
        Modules.get().add(new AutoRefreshEnchantmentBook());
        Modules.get().add(new AutoUpgradeTools());
        Modules.get().add(new PearlBot());
        Modules.get().add(new AutoMine());
        Modules.get().add(new AutoLogin());

        Modules.get().add(new BetterDirection());
        Modules.get().add(new BetterChat());
        Modules.get().add(new EditableChatHistory());
        Modules.get().add(new FakeChatFor3C3U());

        Modules.get().add(new PacketMine());
        Modules.get().add(new KillAura());

    }
    @PostInit
    public static void hideModulesPostInit() {
        // 此时 Config 已从 config.nbt 加载完毕
        List<Module> hiddenList = Config.get().hiddenModules.get();
        for (Module m : modulesToHide) {
            if (!hiddenList.contains(m)) {
                hiddenList.add(m);
            }
        }
        LOG.info("[Aurora] PostInit 已强制隐藏 {} 个子模块", modulesToHide.size());
    }

    @Override
    public void onRegisterCategories() {

        Modules.registerCategory(CATEGORYELYTRA);
        Modules.registerCategory(CATEGORYPRODUCTION);
        Modules.registerCategory(CATEGORYOTHER);
        Modules.registerCategory(CATEGORYCOMBAT);
    }

    @Override
    public String getPackage() {
        return "com.aurora.addon";
    }

    @Override
    public GithubRepo getRepo() {
        return new GithubRepo("MeteorDevelopment", "meteor-addon-template");
    }
}
