package com.aurora.addon.modules.production;

import com.aurora.addon.Aurora;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.ServerConnectBeginEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.screens.EditSystemScreen;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.gui.widgets.pressable.WMinus;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.System;
import meteordevelopment.meteorclient.systems.Systems;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.network.packet.c2s.play.CommandExecutionC2SPacket;

import java.util.ArrayList;
import java.util.List;

public class AutoLogin extends Module {

    public static AutoLogin INSTANCE;

    private boolean check = false;
    private String pw;
    private String lastIp = "";

    private final SettingGroup sgGeneral = this.settings.getDefaultGroup();

    public final Setting<Boolean> autoSave = sgGeneral.add(new BoolSetting.Builder()
            .name("自动保存")
            .description("登录、注册或改密时自动保存账号密码")
            .defaultValue(true)
            .build()
    );

    public final Setting<String> loginCommand = sgGeneral.add(new StringSetting.Builder()
            .name("登录指令")
            .description("自动登录时发送的指令，不含斜杠，例如 l")
            .defaultValue("l")
            .build()
    );

    public final Setting<String> registerCommand = sgGeneral.add(new StringSetting.Builder()
            .name("注册指令")
            .description("识别注册指令并保存密码，不含斜杠，例如 reg")
            .defaultValue("reg")
            .build()
    );

    public final Setting<String> cpCommand = sgGeneral.add(new StringSetting.Builder()
            .name("改密指令")
            .description("识别改密指令并保存新密码，不含斜杠，例如 cp")
            .defaultValue("cp")
            .build()
    );

    public AutoLogin() {
        super(Aurora.CATEGORYPRODUCTION, "自动登录", "自动登录服务器");
        INSTANCE = this;

        // 确保账号存储系统已注册
        AutoLoginAccounts.get();

        MeteorClient.EVENT_BUS.subscribe(new StaticListener());
    }

    private List<AutoLoginAccount> accounts() {
        return AutoLoginAccounts.get().getAccounts();
    }

    private class StaticListener {
        @EventHandler
        private void onGameJoined(ServerConnectBeginEvent event) {
            check = false;
            lastIp = event.address.getAddress();

            for (AutoLoginAccount account : accounts()) {
                if (account.username.get().equals(mc.getSession().getUsername())
                        && account.serverIp.get().equals(event.address.getAddress())) {
                    check = true;
                    pw = account.password.get();
                }
            }
        }
    }

    @EventHandler
    public void onMessageSend(PacketEvent.Send event) {
        if (event.packet instanceof CommandExecutionC2SPacket packet && autoSave.get()) {
            String message = packet.command();
            String[] args = message.split(" ");
            if (args.length < 2) return;

            String password;
            if (args[0].equals(cpCommand.get())) {
                if (args.length < 3) return;
                password = args[2];
            } else if (args[0].equals(loginCommand.get()) || args[0].equals(registerCommand.get())) {
                password = args[1];
            } else {
                return;
            }

            String username = mc.getSession().getUsername();
            String server = lastIp;

            for (AutoLoginAccount account : accounts()) {
                if (account.username.get().equals(username)
                        && account.serverIp.get().equals(server)) {
                    account.password.set(password);
                    AutoLoginAccounts.get().save();
                    return;
                }
            }

            AutoLoginAccount account = new AutoLoginAccount();
            account.username.set(username);
            account.serverIp.set(server);
            account.password.set(password);
            AutoLoginAccounts.get().add(account);
        }
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (check) {
            if (mc.getNetworkHandler() == null) return;
            if (pw == null) return;
            mc.getNetworkHandler().sendPacket(new CommandExecutionC2SPacket(loginCommand.get() + " " + pw));
            check = false;
        }
    }

    @Override
    public WWidget getWidget(GuiTheme theme) {
        WTable table = theme.table();
        initTable(theme, table);
        return table;
    }

    private void initTable(GuiTheme theme, WTable table) {
        table.clear();

        table.add(theme.label("用户名"));
        table.add(theme.label("服务器"));
        table.add(theme.label("密码"));
        table.row();

        for (AutoLoginAccount account : accounts()) {
            table.add(theme.label(account.username.get()));
            table.add(theme.label(account.serverIp.get() + "  "));
            table.add(theme.label(account.password.get()));

            WButton edit = table.add(theme.button("编辑")).widget();
            edit.action = () -> mc.setScreen(new EditAccountScreen(theme, account, () -> initTable(theme, table)));

            WMinus remove = table.add(theme.minus()).widget();
            remove.action = () -> {
                AutoLoginAccounts.get().remove(account);
                initTable(theme, table);
            };

            table.row();
        }

        table.row();
        table.add(theme.horizontalSeparator()).expandX();
        table.row();

        WButton createAccount = table.add(theme.button("创建账号")).expandX().widget();
        createAccount.action = () -> mc.setScreen(
                new EditAccountScreen(theme, null, () -> initTable(theme, table))
        );
    }

    private class EditAccountScreen extends EditSystemScreen<AutoLoginAccount> {
        public EditAccountScreen(GuiTheme theme, AutoLoginAccount value, Runnable reload) {
            super(theme, value, reload);
            if (value == null) {
                this.value.username.set(mc.getSession().getUsername());
                this.value.serverIp.set(lastIp);
            }
        }

        @Override
        public AutoLoginAccount create() {
            return new AutoLoginAccount();
        }

        @Override
        public boolean save() {
            if (value.username.get().isBlank()) return false;

            if (!accounts().contains(value)) {
                AutoLoginAccounts.get().add(value);
            } else {
                AutoLoginAccounts.get().save();
            }
            return true;
        }

        @Override
        public Settings getSettings() {
            return value.settings;
        }
    }

    public static class AutoLoginAccount {
        public final Settings settings = new Settings();
        private final SettingGroup sgGeneral = settings.getDefaultGroup();

        public final Setting<String> username = sgGeneral.add(new StringSetting.Builder()
                .name("用户名")
                .description("账号对应的游戏用户名")
                .defaultValue("")
                .build()
        );

        public final Setting<String> serverIp = sgGeneral.add(new StringSetting.Builder()
                .name("服务器地址")
                .description("账号对应的服务器地址")
                .defaultValue("")
                .build()
        );

        public final Setting<String> password = sgGeneral.add(new StringSetting.Builder()
                .name("密码")
                .description("账号登录密码")
                .defaultValue("")
                .build()
        );
    }

    public static class AutoLoginAccounts extends System<AutoLoginAccounts> {

        private final List<AutoLoginAccount> accounts = new ArrayList<>();

        public AutoLoginAccounts() {
            super("autologin-accounts");
        }

        public static AutoLoginAccounts get() {
            AutoLoginAccounts system = Systems.get(AutoLoginAccounts.class);
            if (system == null) {
                system = new AutoLoginAccounts();
                Systems.add(system);
            }
            return system;
        }

        public List<AutoLoginAccount> getAccounts() {
            return accounts;
        }

        public void add(AutoLoginAccount acc) {
            accounts.add(acc);
            save();
        }

        public void remove(AutoLoginAccount acc) {
            accounts.remove(acc);
            save();
        }

        @Override
        public NbtCompound toTag() {
            NbtCompound tag = new NbtCompound();
            NbtList list = new NbtList();

            for (AutoLoginAccount acc : accounts) {
                NbtCompound t = new NbtCompound();
                t.putString("username", acc.username.get());
                t.putString("ip", acc.serverIp.get());
                t.putString("password", acc.password.get());
                list.add(t);
            }

            tag.put("accounts", list);
            return tag;
        }

        @Override
        public AutoLoginAccounts fromTag(NbtCompound tag) {
            accounts.clear();

            NbtList list = tag.getListOrEmpty("accounts");

            for (NbtElement e : list) {
                NbtCompound t = (NbtCompound) e;

                AutoLoginAccount acc = new AutoLoginAccount();
                acc.username.set(t.getString("username", ""));
                acc.serverIp.set(t.getString("ip", ""));
                acc.password.set(t.getString("password", ""));

                accounts.add(acc);
            }

            return this;
        }
    }
}