package in.fellaguy.StructureExplorer.fabric.client;

import in.fellaguy.StructureExplorer.network.ExplorerPayloads.Instances;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.Discovery;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.InstanceData;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.PlayerEntry;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.StructureEntry;
import in.fellaguy.StructureExplorer.network.GuiTarget;
import in.fellaguy.StructureExplorer.network.GuiTarget.Kind;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

public class ExplorerScreen extends Screen {
    // Colors (ARGB - alpha is required for text since 1.21.6)
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GREY = 0xFFAAAAAA;
    private static final int DARK_GREY = 0xFF666666;
    private static final int GOLD = 0xFFFFAA00;
    private static final int YELLOW = 0xFFFFFF55;
    private static final int GREEN = 0xFF55FF55;
    private static final int AQUA = 0xFF55FFFF;
    private static final int SILVER = 0xFFC8C8C8;
    private static final int BRONZE = 0xFFD08A4A;
    private static final int PANEL = 0xB0000000;
    private static final int ROW_ALT = 0x14FFFFFF;
    private static final int ROW_HOVER = 0x30FFFFFF;
    private static final int ROW_SELF = 0x2855FF55;

    private static final int ROW_H = 20;
    private static final int BANNER_H = 16;

    // --- Navigation state ---

    private static final class View {
        final Kind kind;
        UUID player;            // DISCOVERIES: whose list. STRUCTURE (instances mode): whose instances
        ResourceLocation structure;   // STRUCTURE
        boolean instancesMode;  // STRUCTURE: show instances instead of discoverers
        int page;
        String search = "";
        int filter;
        int sort;
        String namespace;       // null = all
        boolean here;           // STRUCTURES: only the structures the player is currently inside

        View(Kind kind) {
            this.kind = kind;
        }
    }

    // A dropdown-like button that cycles through options
    private record Cycle(String label, String[] options, IntSupplier get, IntConsumer set, boolean rebuild) {
        Component message() {
            return Component.literal(label + ": " + options[Math.floorMod(get.getAsInt(), options.length)]);
        }
    }

    private interface Row {
        void render(GuiGraphics g, int x, int y, int w, int mouseX, int mouseY, boolean hovered);

        default void click(int relX, int w) {}

        default List<Component> tooltip(int relX, int w) {
            return null;
        }
    }

    private ExplorerData data;
    private View view;
    private final Deque<View> history = new ArrayDeque<>();
    private final Map<String, List<InstanceData>> instanceCache = new HashMap<>();
    private final Set<String> pendingInstances = new HashSet<>();

    private List<Row> rows = List.of();
    private boolean rowsDirty = true;
    private Component emptyMessage = Component.empty();

    private int left, right, top, bottom, headerTop, listTop, listBottom, footerY, bannerTop;
    private EditBox searchBox;
    private Button prevButton, nextButton;
    private String status;
    private long statusUntil;

    // --- Opening ---

    public static void open(Minecraft mc, ExplorerSnapshot snapshot, GuiTarget target) {
        if (mc.screen instanceof ExplorerScreen screen) {
            screen.accept(snapshot, target);
        } else {
            mc.setScreen(new ExplorerScreen(snapshot, target));
        }
    }

    private ExplorerScreen(ExplorerSnapshot snapshot, GuiTarget target) {
        super(Component.literal("Structure Explorer"));
        this.data = new ExplorerData(snapshot);
        this.view = viewFor(target);
    }

    private void accept(ExplorerSnapshot snapshot, GuiTarget target) {
        this.data = new ExplorerData(snapshot);
        instanceCache.clear();
        pendingInstances.clear();
        if (target.kind() == Kind.KEEP) {
            rowsDirty = true;
            rebuildWidgets();
            setStatus("Refreshed");
        } else {
            navigate(viewFor(target));
        }
    }

    public void acceptInstances(Instances payload) {
        String key = instanceKey(payload.player(), payload.structure());
        instanceCache.put(key, payload.instances());
        pendingInstances.remove(key);
        rowsDirty = true;
    }

    private View viewFor(GuiTarget target) {
        UUID viewer = data.viewer();
        View v;
        switch (target.kind()) {
            case DISCOVERIES -> {
                v = new View(Kind.DISCOVERIES);
                v.player = target.player() != null ? target.player() : viewer;
            }
            case STRUCTURE -> {
                v = new View(Kind.STRUCTURE);
                v.structure = target.structure();
                v.player = viewer;
            }
            case INSTANCES -> {
                v = new View(Kind.STRUCTURE);
                v.structure = target.structure();
                v.player = target.player() != null ? target.player() : viewer;
                v.instancesMode = true;
            }
            case PLAYERS, STRUCTURES, LEADERBOARD, RECENT -> v = new View(target.kind());
            default -> {
                v = new View(Kind.DISCOVERIES);
                v.player = viewer;
            }
        }
        return v;
    }

    private void navigate(View next) {
        history.push(view);
        while (history.size() > 64) history.removeLast();
        view = next;
        rowsDirty = true;
        rebuildWidgets();
    }

    private void back() {
        if (history.isEmpty()) return;
        view = history.pop();
        rowsDirty = true;
        rebuildWidgets();
    }

    private void openTab(Kind kind) {
        View v = new View(kind);
        if (kind == Kind.DISCOVERIES) v.player = data.viewer();
        navigate(v);
    }

    private void openPlayer(UUID uuid) {
        View v = new View(Kind.DISCOVERIES);
        v.player = uuid;
        navigate(v);
    }

    private void openStructure(int index) {
        View v = new View(Kind.STRUCTURE);
        v.structure = data.structures.get(index).id();
        v.player = data.viewer();
        navigate(v);
    }

    private boolean isTabActive(Kind kind) {
        if (view.here) return false;
        if (kind == Kind.DISCOVERIES) return view.kind == Kind.DISCOVERIES && data.viewer().equals(view.player);
        return view.kind == kind;
    }

    // --- Layout & widgets ---

    @Override
    protected void init() {
        int panelW = Math.min(width - 12, 520);
        left = (width - panelW) / 2;
        right = left + panelW;
        top = 6;
        bottom = height - 6;

        // Tabs
        Kind[] tabs = {Kind.DISCOVERIES, Kind.PLAYERS, Kind.STRUCTURES, Kind.LEADERBOARD, Kind.RECENT};
        String[] longLabels = {"My Discoveries", "Players", "Structures", "Leaderboard", "Recent"};
        String[] shortLabels = {"Mine", "Players", "All", "Top", "Recent"};
        for (int i = 0; i < tabs.length; i++) {
            Kind kind = tabs[i];
            // Spread the leftover pixels so the last tab ends flush with the right edge
            int tabX = left + i * (panelW + 2) / tabs.length;
            int tabW = left + (i + 1) * (panelW + 2) / tabs.length - 2 - tabX;
            String label = font.width(longLabels[i]) + 8 <= tabW ? longLabels[i] : shortLabels[i];
            Button b = Button.builder(Component.literal(label), btn -> openTab(kind))
                .bounds(tabX, top, tabW, 20).build();
            b.active = !isTabActive(kind);
            addRenderableWidget(b);
        }

        // Back, search and the view's filter/sort buttons
        int y2 = top + 24;
        Button backButton = Button.builder(Component.literal("<"), b -> back())
            .bounds(left, y2, 20, 20)
            .tooltip(Tooltip.create(Component.literal("Back (Backspace or mouse back button)")))
            .build();
        backButton.active = !history.isEmpty();
        addRenderableWidget(backButton);

        List<Cycle> cycles = controls();
        int[] widths = new int[cycles.size()];
        int controlsW = 0;
        for (int i = 0; i < cycles.size(); i++) {
            Cycle c = cycles.get(i);
            int w = 0;
            for (String opt : c.options()) w = Math.max(w, font.width(c.label() + ": " + opt) + 10);
            widths[i] = Math.min(w, 120);
            controlsW += widths[i] + 2;
        }

        int searchX = left + 22;
        int searchW = Math.max(60, right - searchX - controlsW);
        searchBox = new EditBox(font, searchX + 1, y2 + 1, searchW - 2, 18, Component.literal("Search"));
        searchBox.setHint(Component.literal("Search... (Ctrl+F)").withStyle(Style.EMPTY.withColor(DARK_GREY)));
        searchBox.setMaxLength(64);
        searchBox.setValue(view.search);
        searchBox.setResponder(s -> {
            if (s.equals(view.search)) return;
            view.search = s;
            view.page = 0;
            rowsDirty = true;
        });
        addRenderableWidget(searchBox);

        int cx = searchX + searchW + 2;
        for (int i = 0; i < cycles.size(); i++) {
            Cycle c = cycles.get(i);
            Button b = Button.builder(c.message(), btn -> {
                c.set().accept(Math.floorMod(c.get().getAsInt() + 1, c.options().length));
                view.page = 0;
                rowsDirty = true;
                if (c.rebuild()) rebuildWidgets();
                else btn.setMessage(c.message());
            }).bounds(cx, y2, widths[i], 20).build();
            addRenderableWidget(b);
            cx += widths[i] + 2;
        }

        headerTop = y2 + 24;
        listTop = headerTop + headerHeight();
        footerY = bottom - 20;
        // Location banner sits between the list and the footer (only if the server reports the location)
        bannerTop = footerY - 4 - BANNER_H;
        listBottom = hasBanner() ? bannerTop - 4 : footerY - 4;

        // Footer
        prevButton = addRenderableWidget(Button.builder(Component.literal("<"), b -> changePage(-1))
            .bounds(left, footerY, 20, 20).build());
        nextButton = addRenderableWidget(Button.builder(Component.literal(">"), b -> changePage(1))
            .bounds(left + 110, footerY, 20, 20).build());

        Button toggle = Button.builder(commandsLabel(), b -> {
                ExplorerClient.setOpenGuiForCommands(!ClientConfig.get().openGuiForCommands);
                b.setMessage(commandsLabel());
            })
            .bounds(right - 100, footerY, 100, 20)
            .tooltip(Tooltip.create(Component.literal("Whether /explorer commands open this screen (GUI) or print to chat")))
            .build();
        addRenderableWidget(toggle);

        addRenderableWidget(Button.builder(Component.literal("Refresh"), b -> ExplorerClient.requestScreen(GuiTarget.of(Kind.KEEP)))
            .bounds(right - 162, footerY, 60, 20)
            .tooltip(Tooltip.create(Component.literal("Fetch the latest data from the server")))
            .build());
    }

    private static Component commandsLabel() {
        return Component.literal("Commands: " + (ClientConfig.get().openGuiForCommands ? "GUI" : "Chat"));
    }

    private List<Cycle> controls() {
        List<Cycle> list = new ArrayList<>();
        if (view.here) return list;
        switch (view.kind) {
            case DISCOVERIES -> {
                list.add(new Cycle("Show", new String[]{"Found", "Missing", "All"}, () -> view.filter, i -> view.filter = i, false));
                list.add(namespaceCycle());
                list.add(new Cycle("Sort", new String[]{"A-Z", "Newest", "Oldest", "Visits"}, () -> view.sort, i -> view.sort = i, false));
            }
            case PLAYERS -> list.add(new Cycle("Sort", new String[]{"Most found", "A-Z", "Online", "Active"}, () -> view.sort, i -> view.sort = i, false));
            case STRUCTURES -> {
                list.add(new Cycle("Show", new String[]{"All", "Found", "Not found", "Unclaimed"}, () -> view.filter, i -> view.filter = i, false));
                list.add(namespaceCycle());
                list.add(new Cycle("Sort", new String[]{"A-Z", "Most found", "Least found"}, () -> view.sort, i -> view.sort = i, false));
            }
            case LEADERBOARD -> list.add(namespaceCycle());
            case RECENT -> list.add(new Cycle("Show", new String[]{"Everyone", "Only me"}, () -> view.filter, i -> view.filter = i, false));
            case STRUCTURE -> {
                list.add(new Cycle("View", new String[]{"Discoverers", "Instances"}, () -> view.instancesMode ? 1 : 0, i -> {
                    view.instancesMode = i == 1;
                    view.sort = 0;
                    view.search = "";
                    if (view.player == null) view.player = data.viewer();
                }, true));
                if (view.instancesMode) {
                    list.add(new Cycle("Sort", new String[]{"Oldest", "Newest"}, () -> view.sort, i -> view.sort = i, false));
                }
            }
            default -> {}
        }
        return list;
    }

    private Cycle namespaceCycle() {
        String[] options = new String[data.namespaces.size() + 1];
        options[0] = "All";
        for (int i = 0; i < data.namespaces.size(); i++) options[i + 1] = data.namespaces.get(i);
        return new Cycle("Mod", options,
            () -> view.namespace == null ? 0 : data.namespaces.indexOf(view.namespace) + 1,
            i -> view.namespace = i == 0 ? null : data.namespaces.get(i - 1), false);
    }

    private int headerHeight() {
        return switch (view.kind) {
            case DISCOVERIES -> 32;
            case STRUCTURE -> 38;
            default -> 16;
        };
    }

    // --- Paging ---

    private int rowsPerPage() {
        return Math.max(1, (listBottom - listTop) / ROW_H);
    }

    private int pageCount() {
        return Math.max(1, (rows.size() + rowsPerPage() - 1) / rowsPerPage());
    }

    private void changePage(int delta) {
        int page = Math.max(0, Math.min(pageCount() - 1, view.page + delta));
        if (page != view.page) {
            view.page = page;
            playClick();
        }
    }

    // --- Rendering ---

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        super.render(g, mouseX, mouseY, partialTick);
        pendingTooltip = null;
        if (rowsDirty) rebuildRows();

        prevButton.active = view.page > 0;
        nextButton.active = view.page < pageCount() - 1;

        g.fill(left, headerTop - 2, right, listTop - 4, 0x80000000);
        renderHeader(g, mouseX, mouseY);
        renderList(g, mouseX, mouseY);
        renderBanner(g, mouseX, mouseY);

        // Footer text
        String pageText = "Page " + (view.page + 1) + "/" + pageCount();
        g.drawCenteredString(font, pageText, left + 65, footerY + 6, WHITE);
        String info = status != null && System.currentTimeMillis() < statusUntil
            ? status
            : rows.size() + (rows.size() == 1 ? " entry" : " entries");
        int infoColor = status != null && System.currentTimeMillis() < statusUntil ? GREEN : GREY;
        int infoX = left + 136;
        int infoMax = right - 166 - infoX;
        if (infoMax > 20) g.drawString(font, fit(Component.literal(info), infoMax), infoX, footerY + 6, infoColor);

        if (pendingTooltip != null) g.renderComponentTooltip(font, pendingTooltip, mouseX, mouseY);
    }

    // 1.20.1 has no deferred tooltips; remember it and draw it last so it is on top
    private List<Component> pendingTooltip;

    private void tooltip(List<Component> lines) {
        pendingTooltip = lines;
    }

    private void renderList(GuiGraphics g, int mouseX, int mouseY) {
        g.fill(left, listTop - 2, right, listBottom + 2, PANEL);
        g.renderOutline(left, listTop - 2, right - left, listBottom - listTop + 4, 0xFF3A3A3A);

        if (rows.isEmpty()) {
            g.drawCenteredString(font, emptyMessage, (left + right) / 2, (listTop + listBottom) / 2 - 4, GREY);
            return;
        }

        int perPage = rowsPerPage();
        int start = view.page * perPage;
        int end = Math.min(rows.size(), start + perPage);
        int x = left + 2;
        int w = right - left - 4;
        Row hoveredRow = null;
        int hoveredRel = 0;

        for (int i = start; i < end; i++) {
            int y = listTop + (i - start) * ROW_H;
            boolean hovered = mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + ROW_H;
            if ((i & 1) == 1) g.fill(x, y, x + w, y + ROW_H, ROW_ALT);
            if (hovered) {
                g.fill(x, y, x + w, y + ROW_H, ROW_HOVER);
                hoveredRow = rows.get(i);
                hoveredRel = mouseX - x;
            }
            rows.get(i).render(g, x, y, w, mouseX, mouseY, hovered);
        }

        if (hoveredRow != null) {
            List<Component> tip = hoveredRow.tooltip(hoveredRel, w);
            if (tip != null && !tip.isEmpty()) tooltip(tip);
        }
    }

    private void renderHeader(GuiGraphics g, int mouseX, int mouseY) {
        int x = left + 4;
        int y = headerTop;
        switch (view.kind) {
            case DISCOVERIES -> renderDiscoveriesHeader(g, x, y, mouseX, mouseY);
            case STRUCTURE -> renderStructureHeader(g, x, y);
            case PLAYERS -> {
                long online = data.players.stream().filter(p -> isOnline(p)).count();
                g.drawString(font, data.players.size() + " known players, " + online + " online", x, y + 3, GREY);
            }
            case STRUCTURES -> {
                if (view.here) {
                    g.drawString(font, "Structures you are currently within", x, y + 3, GREY);
                    return;
                }
                int claimed = 0;
                for (int i = 0; i < data.structures.size(); i++) {
                    if (data.structures.get(i).inRegistry() && !data.discoverers.get(i).isEmpty()) claimed++;
                }
                g.drawString(font, data.registryCount + " structures, " + claimed + " found by someone ("
                    + percent(claimed, data.registryCount) + ")", x, y + 3, GREY);
            }
            case LEADERBOARD -> {
                int rank = data.rank(data.viewer(), view.namespace);
                long ranked = data.players.stream().filter(p -> data.countFor(p.uuid(), view.namespace) > 0).count();
                int total = 0;
                for (PlayerEntry p : data.players) total += data.countFor(p.uuid(), view.namespace);
                String scope = view.namespace == null ? "" : " in " + view.namespace;
                String text = (rank > 0 ? "Your rank: #" + rank + " of " + ranked : "You are not ranked yet")
                    + scope + "  |  Server total: " + total + " discoveries";
                g.drawString(font, fit(Component.literal(text), right - x - 4), x, y + 3, GREY);
            }
            case RECENT -> g.drawString(font, "Latest first discoveries across the server", x, y + 3, GREY);
            default -> {}
        }
    }

    private void renderDiscoveriesHeader(GuiGraphics g, int x, int y, int mouseX, int mouseY) {
        UUID uuid = view.player;
        String name = data.name(uuid);
        boolean self = uuid.equals(data.viewer());

        PlayerHeads.draw(g, uuid, name, x, y + 2, 24);
        Component title = Component.literal(self ? "Your discoveries" : name + "'s discoveries").withStyle(Style.EMPTY.withColor(self ? WHITE : AQUA));
        g.drawString(font, title, x + 30, y + 3, WHITE);
        if (PlayerHeads.isOnline(uuid)) {
            g.drawString(font, "●", x + 32 + font.width(title), y + 3, GREEN);
        }

        int found = data.countFor(uuid, view.namespace);
        int total = data.totalFor(view.namespace);
        int barW = Math.min(160, right - x - 200);
        int barX = x + 30;
        int barY = y + 16;
        bar(g, barX, barY, barW, 8, total == 0 ? 0 : (float) found / total, GREEN);
        String progress = found + " / " + total + " (" + percent(found, total) + ")"
            + (view.namespace != null ? " in " + view.namespace : "");
        g.drawString(font, progress, barX + barW + 6, barY, WHITE);

        int rank = data.rank(uuid, null);
        String rankText = rank > 0 ? "Rank #" + rank : "Unranked";
        g.drawString(font, rankText, right - 4 - font.width(rankText), y + 3, GOLD);
        int firsts = data.firstDiscoveries.getOrDefault(uuid, 0);
        if (firsts > 0) {
            String firstText = "★ First to find " + firsts;
            g.drawString(font, firstText, right - 4 - font.width(firstText), y + 16, YELLOW);
        }

        // Per-mod breakdown when hovering the progress bar
        if (mouseX >= barX && mouseX < barX + barW && mouseY >= barY - 2 && mouseY < barY + 10) {
            List<Component> lines = new ArrayList<>();
            lines.add(Component.literal("Progress by mod").withStyle(Style.EMPTY.withColor(GOLD)));
            for (String ns : data.namespaces) {
                int t = data.totalFor(ns);
                if (t == 0) continue;
                lines.add(Component.literal(ns + ": " + data.countFor(uuid, ns) + " / " + t).withStyle(Style.EMPTY.withColor(GREY)));
            }
            tooltip(lines);
        }
    }

    private void renderStructureHeader(GuiGraphics g, int x, int y) {
        int idx = data.structureIndex.getOrDefault(view.structure, -1);
        if (idx < 0) {
            g.drawString(font, view.structure.toString(), x, y + 2, WHITE);
            g.drawString(font, "This structure is not known to the server.", x, y + 14, GREY);
            return;
        }
        StructureEntry s = data.structures.get(idx);
        g.drawString(font, fit(s.name(), right - x - 4), x, y + 2, WHITE);

        String idLine = s.id().toString() + (s.inRegistry() ? "" : "  (no longer loaded)");
        g.drawString(font, fit(Component.literal(idLine), right - x - 4), x, y + 13, DARK_GREY);

        int found = data.discoverers.get(idx).size();
        int players = data.players.size();
        Discovery mine = data.discovery(data.viewer(), idx);
        String line3 = "Found by " + found + " of " + players + " players (" + percent(found, players) + ")";
        g.drawString(font, line3, x, y + 25, GREY);
        int lx = x + font.width(line3) + 10;
        if (view.instancesMode) {
            String who = data.name(view.player);
            String text = "Instances for ";
            g.drawString(font, text, lx, y + 25, GREY);
            lx += font.width(text);
            PlayerHeads.draw(g, view.player, who, lx, y + 24, 10);
            g.drawString(font, who, lx + 12, y + 25, AQUA);
        } else if (mine != null) {
            String text = "✔ You found it" + (mine.firstFound() > 0 ? " on " + dateTime(mine.firstFound()) : "");
            g.drawString(font, fit(Component.literal(text), right - lx - 4), lx, y + 25, GREEN);
        } else {
            g.drawString(font, "You have not found it yet", lx, y + 25, DARK_GREY);
        }
    }

    // --- Location banner ---

    private boolean hasBanner() {
        return ExplorerClient.location() != null;
    }

    private boolean overBanner(double mx, double my) {
        return hasBanner() && mx >= left && mx < right && my >= bannerTop && my < bannerTop + BANNER_H;
    }

    private Component structureName(ResourceLocation id) {
        int idx = data.structureIndex.getOrDefault(id, -1);
        return idx >= 0 ? data.structures.get(idx).name() : Component.literal(id.toString());
    }

    private void renderBanner(GuiGraphics g, int mouseX, int mouseY) {
        List<ResourceLocation> here = ExplorerClient.location();
        if (here == null) return;
        boolean clickable = !here.isEmpty();
        boolean hovered = clickable && overBanner(mouseX, mouseY);
        g.fill(left, bannerTop, right, bannerTop + BANNER_H, PANEL);
        if (hovered) g.fill(left, bannerTop, right, bannerTop + BANNER_H, ROW_HOVER);
        g.renderOutline(left, bannerTop, right - left, BANNER_H, 0xFF3A3A3A);

        int x = left + 6;
        int ty = bannerTop + 4;
        if (!clickable) {
            g.drawString(font, "You are not within a structure", x, ty, GREY);
            return;
        }

        String hint = here.size() == 1 ? "View >" : "Choose >";
        int hintX = right - 6 - font.width(hint);
        g.drawString(font, hint, hintX, ty, hovered ? WHITE : YELLOW);

        MutableComponent text = Component.literal(here.size() == 1 ? "You are in: " : "You are in " + here.size() + " structures: ")
            .withStyle(Style.EMPTY.withColor(GREY));
        for (int i = 0; i < here.size(); i++) {
            if (i > 0) text.append(Component.literal(", ").withStyle(Style.EMPTY.withColor(GREY)));
            text.append(structureName(here.get(i)));
        }
        g.drawString(font, fit(text, hintX - x - 8), x, ty, WHITE);

        if (hovered) {
            List<Component> tip = new ArrayList<>();
            if (here.size() == 1) {
                tip.add(Component.literal("Click to view this structure").withStyle(Style.EMPTY.withColor(YELLOW)));
            } else {
                for (ResourceLocation id : here) tip.add(structureName(id));
                tip.add(Component.literal("Click to choose one").withStyle(Style.EMPTY.withColor(YELLOW)));
            }
            tooltip(tip);
        }
    }

    private void clickBanner() {
        List<ResourceLocation> here = ExplorerClient.location();
        if (here == null || here.isEmpty()) return;
        if (here.size() == 1) {
            View v = new View(Kind.STRUCTURE);
            v.structure = here.get(0);
            v.player = data.viewer();
            navigate(v);
        } else {
            View v = new View(Kind.STRUCTURES);
            v.here = true;
            navigate(v);
        }
    }

    private void bar(GuiGraphics g, int x, int y, int w, int h, float fraction, int color) {
        if (w <= 2) return;
        g.fill(x, y, x + w, y + h, 0xFF000000);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0xFF2E2E2E);
        int fw = (int) ((w - 2) * Math.max(0, Math.min(1, fraction)));
        if (fw > 0) g.fill(x + 1, y + 1, x + 1 + fw, y + h - 1, color);
    }

    // --- Rows ---

    private void rebuildRows() {
        rowsDirty = false;
        String q = view.search.trim().toLowerCase(Locale.ROOT);
        List<Row> list = new ArrayList<>();
        switch (view.kind) {
            case DISCOVERIES -> buildDiscoveryRows(list, q);
            case PLAYERS -> buildPlayerRows(list, q);
            case STRUCTURES -> {
                if (view.here) buildHereRows(list, q);
                else buildStructureRows(list, q);
            }
            case LEADERBOARD -> buildLeaderboardRows(list, q);
            case RECENT -> buildRecentRows(list, q);
            case STRUCTURE -> {
                if (view.instancesMode) buildInstanceRows(list);
                else buildDiscovererRows(list, q);
            }
            default -> {}
        }
        rows = list;
        view.page = Math.max(0, Math.min(view.page, pageCount() - 1));
    }

    private boolean matches(int structure, String q) {
        if (view.namespace != null && !data.structures.get(structure).id().getNamespace().equals(view.namespace)) return false;
        return q.isEmpty() || data.searchKeys.get(structure).contains(q);
    }

    private Comparator<Integer> byName() {
        return Comparator.comparing(i -> data.structures.get(i).name().getString(), String.CASE_INSENSITIVE_ORDER);
    }

    // My Discoveries / a player's discoveries
    private void buildDiscoveryRows(List<Row> list, String q) {
        UUID target = view.player;
        Map<Integer, Discovery> found = data.discoveriesOf(target);
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < data.structures.size(); i++) {
            boolean has = found.containsKey(i);
            boolean include = switch (view.filter) {
                case 0 -> has;
                case 1 -> !has && data.structures.get(i).inRegistry();
                default -> has || data.structures.get(i).inRegistry();
            };
            if (include && matches(i, q)) idx.add(i);
        }
        Comparator<Integer> cmp = switch (view.sort) {
            case 1 -> Comparator.comparingLong((Integer i) -> found.containsKey(i) ? found.get(i).firstFound() : Long.MIN_VALUE).reversed();
            case 2 -> Comparator.comparingLong((Integer i) -> {
                Discovery d = found.get(i);
                return d == null || d.firstFound() < 0 ? Long.MAX_VALUE : d.firstFound();
            });
            case 3 -> Comparator.comparingInt((Integer i) -> found.containsKey(i) ? found.get(i).instanceCount() : -1).reversed();
            default -> byName();
        };
        idx.sort(cmp.thenComparing(byName()));
        for (int i : idx) list.add(discoveryRow(i, target, found.get(i)));

        emptyMessage = Component.literal(view.filter == 1 ? "Nothing left to find here!"
            : found.isEmpty() ? "No structures discovered yet." : "No matches.");
    }

    private Row discoveryRow(int idx, UUID target, Discovery d) {
        StructureEntry s = data.structures.get(idx);
        boolean first = d != null && isFirst(idx, target);
        return new Row() {
            @Override
            public void render(GuiGraphics g, int x, int y, int w, int mx, int my, boolean hovered) {
                int ty = y + 6;
                if (first) g.drawString(font, "★", x + 4, ty, GOLD);
                String right = d == null ? "Not found"
                    : (d.firstFound() > 0 ? dateShort(d.firstFound()) : "")
                      + (data.snapshot.trackInstances() && d.instanceCount() > 0 ? "   x" + d.instanceCount() : "");
                int rw = font.width(right);
                g.drawString(font, right, x + w - 4 - rw, ty, d == null ? DARK_GREY : GREY);
                int nameMax = w - 16 - rw - 10;
                if (d == null) {
                    g.drawString(font, fit(Component.literal(s.name().getString()), nameMax), x + 14, ty, DARK_GREY);
                } else {
                    g.drawString(font, fit(s.name(), nameMax), x + 14, ty, WHITE);
                }
            }

            @Override
            public void click(int relX, int w) {
                openStructure(idx);
            }

            @Override
            public List<Component> tooltip(int relX, int w) {
                List<Component> t = new ArrayList<>();
                t.add(s.name());
                t.add(Component.literal(s.id().toString()).withStyle(Style.EMPTY.withColor(DARK_GREY)));
                if (d == null) {
                    t.add(Component.literal("Not discovered yet").withStyle(Style.EMPTY.withColor(GREY)));
                } else {
                    if (d.firstFound() > 0) t.add(Component.literal("First found: " + dateTime(d.firstFound())).withStyle(Style.EMPTY.withColor(GREY)));
                    List<UUID> ds = data.discoverers.get(idx);
                    int pos = ds.indexOf(target) + 1;
                    if (d.firstFound() > 0) {
                        t.add(Component.literal(ordinal(pos) + " of " + ds.size() + " discoverers").withStyle(Style.EMPTY.withColor(first ? GOLD : GREY)));
                    }
                    if (data.snapshot.trackInstances()) t.add(Component.literal("Instances: " + d.instanceCount()).withStyle(Style.EMPTY.withColor(GREY)));
                }
                t.add(Component.literal("Click for details").withStyle(Style.EMPTY.withColor(YELLOW)));
                return t;
            }
        };
    }

    private boolean isFirst(int idx, UUID uuid) {
        List<UUID> ds = data.discoverers.get(idx);
        if (ds.isEmpty() || !ds.get(0).equals(uuid)) return false;
        Discovery d = data.discovery(uuid, idx);
        return d != null && d.firstFound() >= 0;
    }

    // Players tab
    private void buildPlayerRows(List<Row> list, String q) {
        List<PlayerEntry> players = new ArrayList<>();
        for (PlayerEntry p : data.players) {
            if (q.isEmpty() || p.name().toLowerCase(Locale.ROOT).contains(q)) players.add(p);
        }
        Comparator<PlayerEntry> byCount = Comparator.comparingInt((PlayerEntry p) -> data.countFor(p.uuid(), null)).reversed();
        Comparator<PlayerEntry> byName = Comparator.comparing(PlayerEntry::name, String.CASE_INSENSITIVE_ORDER);
        Comparator<PlayerEntry> cmp = switch (view.sort) {
            case 1 -> byName;
            case 2 -> Comparator.comparing((PlayerEntry p) -> !isOnline(p)).thenComparing(byCount);
            case 3 -> Comparator.comparingLong((PlayerEntry p) -> data.lastActivity(p.uuid())).reversed();
            default -> byCount;
        };
        players.sort(cmp.thenComparing(byName));
        for (PlayerEntry p : players) list.add(playerRow(p));
        emptyMessage = Component.literal(q.isEmpty() ? "No players known yet." : "No matches.");
    }

    private Row playerRow(PlayerEntry p) {
        int count = data.countFor(p.uuid(), null);
        int total = data.registryCount;
        return new Row() {
            @Override
            public void render(GuiGraphics g, int x, int y, int w, int mx, int my, boolean hovered) {
                int ty = y + 6;
                PlayerHeads.draw(g, p.uuid(), p.name(), x + 4, y + 2, 16);
                boolean self = p.uuid().equals(data.viewer());
                g.drawString(font, p.name(), x + 26, ty, self ? GREEN : AQUA);
                if (isOnline(p)) g.drawString(font, "●", x + 28 + font.width(p.name()), ty, GREEN);

                String countText = count + " / " + total;
                int cw = font.width(countText);
                g.drawString(font, countText, x + w - 4 - cw, ty, WHITE);
                int colW = font.width(total + " / " + total); // fixed column so bars line up
                int barW = 60;
                int barX = x + w - 10 - colW - barW;
                bar(g, barX, y + 6, barW, 8, total == 0 ? 0 : (float) count / total, GREEN);

                int rank = data.rank(p.uuid(), null);
                String mid = rank > 0 ? "#" + rank : "";
                long last = data.lastActivity(p.uuid());
                if (last > 0 && w > 320) mid = ago(last) + "   " + mid;
                g.drawString(font, mid, barX - 8 - font.width(mid), ty, GREY);
            }

            @Override
            public void click(int relX, int w) {
                openPlayer(p.uuid());
            }

            @Override
            public List<Component> tooltip(int relX, int w) {
                List<Component> t = new ArrayList<>();
                t.add(Component.literal(p.name()).withStyle(Style.EMPTY.withColor(AQUA)));
                t.add(Component.literal(isOnline(p) ? "Online" : "Offline").withStyle(Style.EMPTY.withColor(isOnline(p) ? GREEN : DARK_GREY)));
                t.add(Component.literal("Found " + count + " of " + total + " structures (" + percent(count, total) + ")").withStyle(Style.EMPTY.withColor(GREY)));
                int firsts = data.firstDiscoveries.getOrDefault(p.uuid(), 0);
                if (firsts > 0) t.add(Component.literal("★ First to find " + firsts).withStyle(Style.EMPTY.withColor(YELLOW)));
                long last = data.lastActivity(p.uuid());
                if (last > 0) t.add(Component.literal("Last discovery: " + dateTime(last)).withStyle(Style.EMPTY.withColor(GREY)));
                t.add(Component.literal("Click to view discoveries").withStyle(Style.EMPTY.withColor(YELLOW)));
                return t;
            }
        };
    }

    // Structures tab
    private void buildStructureRows(List<Row> list, String q) {
        UUID viewer = data.viewer();
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < data.structures.size(); i++) {
            boolean reg = data.structures.get(i).inRegistry();
            boolean mine = data.discovery(viewer, i) != null;
            boolean claimed = !data.discoverers.get(i).isEmpty();
            boolean include = switch (view.filter) {
                case 1 -> mine;
                case 2 -> reg && !mine;
                case 3 -> reg && !claimed;
                default -> reg || claimed;
            };
            if (include && matches(i, q)) idx.add(i);
        }
        Comparator<Integer> cmp = switch (view.sort) {
            case 1 -> Comparator.comparingInt((Integer i) -> data.discoverers.get(i).size()).reversed();
            case 2 -> Comparator.comparingInt((Integer i) -> data.discoverers.get(i).size());
            default -> byName();
        };
        idx.sort(cmp.thenComparing(byName()));
        for (int i : idx) list.add(structureRow(i));
        emptyMessage = Component.literal("No matches.");
    }

    // Structures the player is currently inside (from the location banner)
    private void buildHereRows(List<Row> list, String q) {
        List<ResourceLocation> here = ExplorerClient.location();
        emptyMessage = Component.literal("You are not within a structure.");
        if (here == null) return;
        for (ResourceLocation id : here) {
            int idx = data.structureIndex.getOrDefault(id, -1);
            if (idx >= 0 && matches(idx, q)) list.add(structureRow(idx));
        }
        if (!here.isEmpty()) emptyMessage = Component.literal("No matches.");
    }

    private Row structureRow(int idx) {
        StructureEntry s = data.structures.get(idx);
        List<UUID> ds = data.discoverers.get(idx);
        boolean mine = data.discovery(data.viewer(), idx) != null;
        return new Row() {
            @Override
            public void render(GuiGraphics g, int x, int y, int w, int mx, int my, boolean hovered) {
                int ty = y + 6;
                if (mine) g.drawString(font, "✔", x + 4, ty, GREEN);
                String right = ds.isEmpty() ? "Unclaimed" : ds.size() + (ds.size() == 1 ? " player" : " players");
                int rw = font.width(right);
                int rx = x + w - 4 - rw;
                g.drawString(font, right, rx, ty, ds.isEmpty() ? DARK_GREY : GREY);
                int heads = Math.min(5, ds.size());
                int hx = rx - 6 - heads * 9;
                for (int i = 0; i < heads; i++) {
                    UUID u = ds.get(i);
                    PlayerHeads.draw(g, u, data.name(u), hx + i * 9, y + 5, 10);
                }
                g.drawString(font, fit(s.name(), hx - x - 20), x + 16, ty, WHITE);
            }

            @Override
            public void click(int relX, int w) {
                openStructure(idx);
            }

            @Override
            public List<Component> tooltip(int relX, int w) {
                List<Component> t = new ArrayList<>();
                t.add(s.name());
                t.add(Component.literal(s.id().toString()).withStyle(Style.EMPTY.withColor(DARK_GREY)));
                t.add(Component.literal("Found by " + ds.size() + " of " + data.players.size() + " players").withStyle(Style.EMPTY.withColor(GREY)));
                for (int i = 0; i < Math.min(8, ds.size()); i++) {
                    Discovery d = data.discovery(ds.get(i), idx);
                    String when = d != null && d.firstFound() > 0 ? " - " + dateShort(d.firstFound()) : "";
                    t.add(Component.literal(" " + ordinal(i + 1) + ": " + data.name(ds.get(i)) + when).withStyle(Style.EMPTY.withColor(i == 0 ? GOLD : GREY)));
                }
                if (ds.size() > 8) t.add(Component.literal(" ...and " + (ds.size() - 8) + " more").withStyle(Style.EMPTY.withColor(DARK_GREY)));
                t.add(Component.literal("Click for details").withStyle(Style.EMPTY.withColor(YELLOW)));
                return t;
            }
        };
    }

    // Leaderboard tab
    private void buildLeaderboardRows(List<Row> list, String q) {
        String ns = view.namespace;
        for (PlayerEntry p : data.leaderboard(ns)) {
            int count = data.countFor(p.uuid(), ns);
            if (count == 0) continue;
            if (!q.isEmpty() && !p.name().toLowerCase(Locale.ROOT).contains(q)) continue;
            list.add(leaderboardRow(p, count, data.rank(p.uuid(), ns), data.totalFor(ns)));
        }
        emptyMessage = Component.literal(q.isEmpty() ? "No discoveries recorded yet." : "No matches.");
    }

    private Row leaderboardRow(PlayerEntry p, int count, int rank, int total) {
        boolean self = p.uuid().equals(data.viewer());
        int rankColor = rank == 1 ? GOLD : rank == 2 ? SILVER : rank == 3 ? BRONZE : GREY;
        return new Row() {
            @Override
            public void render(GuiGraphics g, int x, int y, int w, int mx, int my, boolean hovered) {
                if (self) g.fill(x, y, x + w, y + ROW_H, ROW_SELF);
                int ty = y + 6;
                g.drawString(font, "#" + rank, x + 4, ty, rankColor);
                PlayerHeads.draw(g, p.uuid(), p.name(), x + 30, y + 2, 16);
                g.drawString(font, p.name(), x + 52, ty, self ? GREEN : AQUA);
                if (isOnline(p)) g.drawString(font, "●", x + 54 + font.width(p.name()), ty, GREEN);

                String countText = count + " / " + total + " (" + percent(count, total) + ")";
                int cw = font.width(countText);
                g.drawString(font, countText, x + w - 4 - cw, ty, WHITE);
                int colW = font.width(total + " / " + total + " (100%)"); // fixed column so bars line up
                int barW = Math.min(100, w / 4);
                bar(g, x + w - 10 - colW - barW, y + 6, barW, 8, total == 0 ? 0 : (float) count / total, rank <= 3 ? rankColor : GREEN);
            }

            @Override
            public void click(int relX, int w) {
                openPlayer(p.uuid());
            }

            @Override
            public List<Component> tooltip(int relX, int w) {
                return List.of(Component.literal(p.name()).withStyle(Style.EMPTY.withColor(AQUA)),
                    Component.literal("Click to view discoveries").withStyle(Style.EMPTY.withColor(YELLOW)));
            }
        };
    }

    // Recent tab
    private void buildRecentRows(List<Row> list, String q) {
        for (ExplorerData.RecentEvent e : data.recent) {
            if (view.filter == 1 && !e.player().equals(data.viewer())) continue;
            if (!q.isEmpty() && !data.name(e.player()).toLowerCase(Locale.ROOT).contains(q)
                && !data.searchKeys.get(e.structure()).contains(q)) continue;
            list.add(recentRow(e));
        }
        emptyMessage = Component.literal(q.isEmpty() ? "No dated discoveries yet." : "No matches.");
    }

    private Row recentRow(ExplorerData.RecentEvent e) {
        String name = data.name(e.player());
        StructureEntry s = data.structures.get(e.structure());
        boolean first = isFirst(e.structure(), e.player());
        return new Row() {
            @Override
            public void render(GuiGraphics g, int x, int y, int w, int mx, int my, boolean hovered) {
                int ty = y + 6;
                PlayerHeads.draw(g, e.player(), name, x + 4, y + 2, 16);
                g.drawString(font, name, x + 26, ty, AQUA);
                int sx = x + 26 + font.width(name);
                g.drawString(font, " found ", sx, ty, GREY);
                sx += font.width(" found ");
                String when = ago(e.time());
                int ww = font.width(when);
                g.drawString(font, when, x + w - 4 - ww, ty, GREY);
                int starW = first ? 12 : 0;
                g.drawString(font, fit(s.name(), x + w - 12 - ww - starW - sx), sx, ty, WHITE);
                if (first) g.drawString(font, "★", x + w - 10 - ww - starW, ty, GOLD);
            }

            @Override
            public void click(int relX, int w) {
                if (relX < 26 + font.width(name)) openPlayer(e.player());
                else openStructure(e.structure());
            }

            @Override
            public List<Component> tooltip(int relX, int w) {
                List<Component> t = new ArrayList<>();
                t.add(Component.literal(dateTime(e.time())).withStyle(Style.EMPTY.withColor(GREY)));
                if (first) t.add(Component.literal("★ First discoverer").withStyle(Style.EMPTY.withColor(GOLD)));
                t.add(Component.literal(relX < 26 + font.width(name) ? "Click to view " + name : "Click for structure details").withStyle(Style.EMPTY.withColor(YELLOW)));
                return t;
            }
        };
    }

    // Structure details: discoverers
    private void buildDiscovererRows(List<Row> list, String q) {
        int idx = data.structureIndex.getOrDefault(view.structure, -1);
        emptyMessage = Component.literal("Nobody has discovered this structure yet.");
        if (idx < 0) return;
        List<UUID> ds = data.discoverers.get(idx);
        for (int i = 0; i < ds.size(); i++) {
            UUID u = ds.get(i);
            if (!q.isEmpty() && !data.name(u).toLowerCase(Locale.ROOT).contains(q)) continue;
            list.add(discovererRow(idx, u, i + 1));
        }
        if (!ds.isEmpty()) emptyMessage = Component.literal("No matches.");
    }

    private boolean canViewInstances(UUID uuid) {
        return data.snapshot.trackInstances() && (data.snapshot.viewerSeesAllInstances() || uuid.equals(data.viewer()));
    }

    private Row discovererRow(int idx, UUID uuid, int position) {
        String name = data.name(uuid);
        Discovery d = data.discovery(uuid, idx);
        boolean dated = d != null && d.firstFound() >= 0;
        boolean showLink = canViewInstances(uuid);
        String link = "[Instances]";
        return new Row() {
            @Override
            public void render(GuiGraphics g, int x, int y, int w, int mx, int my, boolean hovered) {
                int ty = y + 6;
                if (dated) g.drawString(font, ordinal(position), x + 4, ty, position == 1 ? GOLD : GREY);
                PlayerHeads.draw(g, uuid, name, x + 32, y + 2, 16);
                g.drawString(font, name, x + 54, ty, uuid.equals(data.viewer()) ? GREEN : AQUA);
                if (PlayerHeads.isOnline(uuid)) g.drawString(font, "●", x + 56 + font.width(name), ty, GREEN);

                int rx = x + w - 4;
                if (showLink) {
                    int lw = font.width(link);
                    boolean over = hovered && mx >= rx - lw;
                    g.drawString(font, link, rx - lw, ty, over ? WHITE : YELLOW);
                    rx -= lw + 10;
                }
                String info = (dated ? dateTime(d.firstFound()) : "Date unknown")
                    + (d != null && data.snapshot.trackInstances() ? "   x" + d.instanceCount() : "");
                g.drawString(font, info, rx - font.width(info), ty, GREY);
            }

            @Override
            public void click(int relX, int w) {
                if (showLink && relX >= w - 4 - font.width(link)) {
                    view.instancesMode = true;
                    view.player = uuid;
                    view.sort = 0;
                    view.search = "";
                    view.page = 0;
                    rowsDirty = true;
                    rebuildWidgets();
                } else {
                    openPlayer(uuid);
                }
            }

            @Override
            public List<Component> tooltip(int relX, int w) {
                if (showLink && relX >= w - 4 - font.width(link)) {
                    return List.of(Component.literal("Show " + name + "'s instances of this structure").withStyle(Style.EMPTY.withColor(YELLOW)));
                }
                return List.of(Component.literal("Click to view " + name + "'s discoveries").withStyle(Style.EMPTY.withColor(YELLOW)));
            }
        };
    }

    // Structure details: instances
    private void buildInstanceRows(List<Row> list) {
        int idx = data.structureIndex.getOrDefault(view.structure, -1);
        UUID target = view.player != null ? view.player : data.viewer();
        boolean self = target.equals(data.viewer());
        String who = self ? "You have" : data.name(target) + " has";

        if (idx < 0 || data.discovery(target, idx) == null) {
            emptyMessage = Component.literal(who + " not discovered this structure yet.");
            return;
        }
        if (!data.snapshot.trackInstances()) {
            emptyMessage = Component.literal("Instance tracking is disabled on this server.");
            return;
        }
        if (!self && !data.snapshot.viewerSeesAllInstances()) {
            emptyMessage = Component.literal("Only operators can view other players' instances on this server.");
            return;
        }

        List<InstanceData> instances;
        if (self) {
            instances = data.viewerInstances.getOrDefault(idx, List.of());
        } else {
            String key = instanceKey(target, view.structure);
            instances = instanceCache.get(key);
            if (instances == null) {
                if (pendingInstances.add(key)) ExplorerClient.requestInstances(target, view.structure);
                emptyMessage = Component.literal("Loading...");
                return;
            }
        }
        if (instances.isEmpty()) {
            emptyMessage = Component.literal(self ? "No instances recorded. Revisit this structure to log it."
                : "No instances recorded. The player must revisit to log them.");
            return;
        }

        // Number instances in the order they were found, then apply the chosen sort
        List<InstanceData> ordered = new ArrayList<>(instances);
        ordered.sort(Comparator.comparingLong(i -> i.timestamp() < 0 ? Long.MAX_VALUE : i.timestamp()));
        List<Row> built = new ArrayList<>();
        for (int i = 0; i < ordered.size(); i++) built.add(instanceRow(ordered.get(i), i + 1));
        if (view.sort == 1) Collections.reverse(built);
        list.addAll(built);
    }

    private Row instanceRow(InstanceData inst, int number) {
        BlockPos pos = inst.origin();
        boolean op = data.isOp();
        String share = "[Share]";
        String copy = "[Copy]";
        String tp = "[TP]";
        return new Row() {
            int tpStart(int w) {
                return w - 4 - font.width(tp);
            }

            int copyStart(int w) {
                return w - 4 - (op ? font.width(tp) + 8 : 0) - font.width(copy);
            }

            int shareStart(int w) {
                return copyStart(w) - 8 - font.width(share);
            }

            boolean over(int relX, int start, String label) {
                return relX >= start && relX < start + font.width(label);
            }

            @Override
            public void render(GuiGraphics g, int x, int y, int w, int mx, int my, boolean hovered) {
                int ty = y + 6;
                g.drawString(font, "#" + number, x + 4, ty, GREY);
                String date = inst.timestamp() > 0 ? dateTime(inst.timestamp()) : "No date stored";
                g.drawString(font, date, x + 34, ty, inst.timestamp() > 0 ? AQUA : DARK_GREY);
                if (pos != null) {
                    String coords = "X " + pos.getX() + "   Y " + pos.getY() + "   Z " + pos.getZ();
                    g.drawString(font, coords, x + 44 + font.width("00/00/0000 00:00"), ty, GREEN);
                    int rel = mx - x;
                    int ss = shareStart(w);
                    g.drawString(font, share, x + ss, ty, hovered && over(rel, ss, share) ? WHITE : YELLOW);
                    int cs = copyStart(w);
                    g.drawString(font, copy, x + cs, ty, hovered && over(rel, cs, copy) ? WHITE : YELLOW);
                    if (op) {
                        int ts = tpStart(w);
                        g.drawString(font, tp, x + ts, ty, hovered && rel >= ts ? WHITE : YELLOW);
                    }
                }
            }

            @Override
            public void click(int relX, int w) {
                if (pos == null) return;
                if (over(relX, shareStart(w), share)) {
                    shareInstance(pos);
                } else if (over(relX, copyStart(w), copy)) {
                    minecraft.keyboardHandler.setClipboard(pos.getX() + " " + pos.getY() + " " + pos.getZ());
                    setStatus("Copied " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
                } else if (op && relX >= tpStart(w) && minecraft.getConnection() != null) {
                    minecraft.getConnection().sendCommand("tp @s " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
                    onClose();
                }
            }

            @Override
            public List<Component> tooltip(int relX, int w) {
                if (pos == null) return null;
                if (over(relX, shareStart(w), share)) {
                    return List.of(Component.literal("Post this location in chat").withStyle(Style.EMPTY.withColor(YELLOW)));
                }
                if (over(relX, copyStart(w), copy)) {
                    return List.of(Component.literal("Copy coordinates to clipboard").withStyle(Style.EMPTY.withColor(YELLOW)));
                }
                if (op && relX >= tpStart(w)) {
                    return List.of(Component.literal("Teleport here (in your current dimension)").withStyle(Style.EMPTY.withColor(YELLOW)));
                }
                return null;
            }
        };
    }

    // Asks the server to post the instance in chat with clickable coordinates. Servers without
    // share support get a plain chat message instead. Short cooldown against double clicks.
    private long lastShare;

    private void shareInstance(BlockPos pos) {
        if (minecraft.getConnection() == null) return;
        long now = System.currentTimeMillis();
        if (now - lastShare < 3000) {
            setStatus("Wait a moment before sharing again");
            return;
        }
        lastShare = now;
        UUID owner = view.player != null ? view.player : data.viewer();
        if (ExplorerClient.shareInstance(owner, view.structure, pos)) {
            setStatus("Shared in chat");
            return;
        }
        int idx = data.structureIndex.getOrDefault(view.structure, -1);
        String name = idx >= 0 ? data.structures.get(idx).name().getString() : view.structure.toString();
        minecraft.getConnection().sendChat(name + " at X " + pos.getX() + ", Y " + pos.getY() + ", Z " + pos.getZ());
        setStatus("Shared in chat");
    }

    // --- Input ---

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;
        if (button == GLFW.GLFW_MOUSE_BUTTON_4) {
            back();
            return true;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;

        if (overBanner(mx, my) && !ExplorerClient.location().isEmpty()) {
            playClick();
            clickBanner();
            return true;
        }

        int x = left + 2;
        int w = right - left - 4;
        if (mx < x || mx >= x + w || my < listTop || my >= listBottom) return false;
        int slot = (int) ((my - listTop) / ROW_H);
        if (slot >= rowsPerPage()) return false;
        int index = view.page * rowsPerPage() + slot;
        if (index >= rows.size()) return false;
        playClick();
        rows.get(index).click((int) mx - x, w);
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollY) {
        if (super.mouseScrolled(mouseX, mouseY, scrollY)) return true;
        if (scrollY != 0 && mouseY >= listTop && mouseY < listBottom) {
            changePage(scrollY > 0 ? -1 : 1);
            return true;
        }
        return false;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        boolean typing = searchBox != null && searchBox.isFocused();
        if (!typing) {
            if (ExplorerClient.openKey.matches(keyCode, scanCode)) {
                onClose();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_BACKSPACE && !history.isEmpty()) {
                back();
                return true;
            }
        }
        if (keyCode == GLFW.GLFW_KEY_F && (modifiers & GLFW.GLFW_MOD_CONTROL) != 0 && searchBox != null) {
            setFocused(searchBox);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_PAGE_UP) {
            changePage(-1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_PAGE_DOWN) {
            changePage(1);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // --- Helpers ---

    private void playClick() {
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0f));
    }

    private void setStatus(String text) {
        status = text;
        statusUntil = System.currentTimeMillis() + 2500;
    }

    private boolean isOnline(PlayerEntry p) {
        return PlayerHeads.isOnline(p.uuid());
    }

    private static String instanceKey(UUID player, ResourceLocation structure) {
        return player + "|" + structure;
    }

    // Truncates a component to fit maxWidth, adding "..." if needed
    private FormattedCharSequence fit(Component text, int maxWidth) {
        if (font.width(text) <= maxWidth) return text.getVisualOrderText();
        int ellipsis = font.width("...");
        FormattedText cut = font.substrByWidth(text, Math.max(0, maxWidth - ellipsis));
        return Language.getInstance().getVisualOrder(FormattedText.composite(cut, FormattedText.of("...")));
    }

    private static String percent(int part, int total) {
        if (total <= 0) return "0%";
        return Math.round(100.0 * part / total) + "%";
    }

    private static String ordinal(int n) {
        String suffix;
        if (n % 100 >= 11 && n % 100 <= 13) suffix = "th";
        else suffix = switch (n % 10) {
            case 1 -> "st";
            case 2 -> "nd";
            case 3 -> "rd";
            default -> "th";
        };
        return n + suffix;
    }

    private String dateTime(long millis) {
        String pattern = data.snapshot.monthDayYear() ? "MM/dd/yyyy HH:mm" : "dd/MM/yyyy HH:mm";
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern(pattern));
    }

    private String dateShort(long millis) {
        String pattern = data.snapshot.monthDayYear() ? "MM/dd/yy" : "dd/MM/yy";
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern(pattern));
    }

    private static String ago(long millis) {
        long s = Math.max(0, (System.currentTimeMillis() - millis) / 1000);
        if (s < 60) return "just now";
        long m = s / 60;
        if (m < 60) return m + "m ago";
        long h = m / 60;
        if (h < 24) return h + "h ago";
        long d = h / 24;
        if (d < 30) return d + "d ago";
        long mo = d / 30;
        if (mo < 12) return mo + "mo ago";
        return (d / 365) + "y ago";
    }
}
