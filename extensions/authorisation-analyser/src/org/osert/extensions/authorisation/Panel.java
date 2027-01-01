package org.osert.extensions.authorisation;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.JsonValue;
import osertsuite.core.SuiteContext;
import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The extension's tab. On top, one address line and Start. Under it a tab for each account, holding its browser at full
 * size, and a tab for the matrix, where the request chosen shows every account's response side by side.
 */
final class Panel implements Engine.View, BrowserPane.Owner {

    private static final String WELCOME = "1. Enter the login URL and press Enter.\n2. Sign in to each account in its tab. Use Add account for more.\n"
            + "3. Click Scope and choose what to test. Nothing is in scope until it is chosen.\n"
            + "4. Optional: click Identifier and select the token claim or cookie that names each account, or double-click a tab to rename it.\n"
            + "5. Click Start and browse in the master tab. The other accounts follow, and every request is replayed for each account.\n"
            + "6. Open the Auth matrix tab for results.";

    private final SuiteContext ctx;
    private final Engine engine;
    private final JPanel root = new JPanel(new BorderLayout());
    private final javax.swing.JTabbedPane tabs = new javax.swing.JTabbedPane();
    private final JPanel matrixTab = new JPanel(new BorderLayout());
    private final JTextArea welcome = Ui.note(WELCOME);
    private final JPanel responses = new JPanel(new GridLayout(1, 1, 6, 0));
    private final Map<String, BrowserPane> panes = new LinkedHashMap<>();
    private List<Account> shown = new ArrayList<>();
    private final JCheckBox unauthenticated = Ui.check("Unauthenticated", false);

    /** The columns of the matrix: each account, then the request with no session when that check is on. */
    private List<Account> columns() {
        List<Account> all = new ArrayList<>(shown);
        if (engine.unauthenticated) all.add(engine.anonymous);
        return all;
    }
    private final MatrixModel matrixModel = new MatrixModel();
    private final JTable matrix;
    private final JTextField address = Ui.field("", 40);
    private final JLabel state = Ui.bold("Stopped");
    private final JLabel status = Ui.label(" ");
    private final JButton start = Ui.primaryButton("Start", "Start or stop replaying the master's requests for every account");
    private final JCheckBox requests = Ui.check("Show request", false);
    private final JButton identifierButton = Ui.button("Identifier", "Select the token claim or cookie that identifies each account");
    private final AtomicBoolean accountsQueued = new AtomicBoolean();

    Panel(SuiteContext ctx, Engine engine) {
        this.ctx = ctx;
        this.engine = engine;
        this.matrix = new JTable(matrixModel);
        build();
        engine.view(this);
    }

    JComponent component() {
        return root;
    }

    /** The extension is going: a matrix in a window of its own goes with it. */
    void close() {
        SwingUtilities.invokeLater(() -> {
            if (detached != null) {
                javax.swing.JFrame window = detached;
                detached = null;
                window.dispose();
            }
        });
    }

    private void build() {
        JButton go = Ui.button("Go", "Open the URL in every account; while running, in the master only");
        JButton add = Ui.button("Add account", "Add an account with an isolated browser profile");
        JButton settings = Ui.button("Settings");
        JButton scope = Ui.button("Scope", "Hosts in scope, and the headers that carry the session on each");
        scope.addActionListener(e -> scope());
        identifierButton.addActionListener(e -> pickIdentifier());
        JButton clear = Ui.button("Clear", "Clear the matrix");
        JButton export = Ui.button("Export");
        address.setToolTipText("URL to open");
        address.addActionListener(e -> go());
        go.addActionListener(e -> go());
        add.addActionListener(e -> {
            Account a = engine.add();
            Account m = engine.master();
            String at = typed();
            engine.open(a, !at.isEmpty() ? at : m != null && !m.url.isBlank() ? m.url : "about:blank");
            showLater(a);
        });
        start.addActionListener(e -> {
            String why = engine.arm(!engine.armed);
            said(why);
            showArmed();
        });
        settings.addActionListener(e -> settings());
        clear.addActionListener(e -> {
            engine.clear();
            for (Account a : engine.accounts) a.latest = null;
            matrixModel.fireTableDataChanged();
            rowChosen();
            accountsChanged();
        });
        export.addActionListener(e -> export());
        requests.addActionListener(e -> rowChosen());
        unauthenticated.setToolTipText("Also send each request with the session headers ticked for its place under Scope removed");
        unauthenticated.addActionListener(e -> {
            Account m = engine.master();
            engine.unauthenticated(unauthenticated.isSelected(), m != null && !m.url.isBlank() ? m.url : typed());
            names = "";
            accountsChanged();
        });

        // Controls keep their width whatever they say, so that nothing on the bar moves when a state or a name changes.
        fixed(start, "Start", "Stop");
        fixed(state, "Running", "Stopped");
        // In the order they are used: open the address, add the accounts, say what is tested and who is who, then start.
        // What acts on the results, and the settings, stand apart at the end.
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        actions.setOpaque(false);
        actions.add(go);
        actions.add(add);
        actions.add(scope);
        actions.add(identifierButton);
        actions.add(unauthenticated);
        actions.add(start);
        actions.add(state);
        actions.add(javax.swing.Box.createHorizontalStrut(16));
        actions.add(clear);
        actions.add(export);
        actions.add(settings);
        JPanel line = new JPanel(new BorderLayout(8, 0));
        line.setOpaque(false);
        line.add(Ui.label("URL:"), BorderLayout.WEST);
        line.add(address, BorderLayout.CENTER);
        line.add(actions, BorderLayout.EAST);
        status.setForeground(Theme.MUTED);
        status.setBorder(Ui.pad(6, 0, 0, 0));
        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        top.setBorder(Ui.pad(10, 14, 8, 14));
        top.add(line, BorderLayout.NORTH);
        top.add(status, BorderLayout.SOUTH);

        Ui.styleTable(matrix);
        matrix.setCellSelectionEnabled(true);
        matrix.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        matrix.setDefaultRenderer(Object.class, new CellRenderer());
        // Lines between the cells, so that a result is read in its own row and column.
        matrix.setShowGrid(true);
        matrix.setGridColor(Theme.MUTED);
        matrix.setIntercellSpacing(new Dimension(1, 1));
        matrix.setRowHeight(matrix.getRowHeight() + 4);
        matrix.getSelectionModel().addListSelectionListener(e -> {
            if (e.getValueIsAdjusting()) return;
            // The tester choosing an earlier request holds it; choosing the newest again follows the requests as they come.
            if (!choosing) following = matrix.getSelectedRow() <= 0;
            rowChosen();
        });
        widths();

        responses.setOpaque(false);
        JPanel inspectorHead = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        inspectorHead.setOpaque(false);
        inspectorHead.setBorder(Ui.pad(6, 14, 6, 14));
        inspectorHead.add(Ui.bold("Responses"));
        inspectorHead.add(requests);
        JButton detach = Ui.button("Detach", "Show the matrix in a window of its own, for a second screen");
        detach.addActionListener(e -> detach(detach));
        inspectorHead.add(detach);
        JPanel inspector = new JPanel(new BorderLayout());
        inspector.setOpaque(false);
        inspector.add(inspectorHead, BorderLayout.NORTH);
        JPanel padded = new JPanel(new BorderLayout());
        padded.setOpaque(false);
        padded.setBorder(Ui.pad(0, 14, 10, 14));
        padded.add(responses, BorderLayout.CENTER);
        inspector.add(padded, BorderLayout.CENTER);

        JSplitPane results = new JSplitPane(JSplitPane.VERTICAL_SPLIT, Ui.scroll(matrix), inspector);
        results.setResizeWeight(0.5);
        results.setBorder(null);
        Ui.balance(results, 0.5);
        matrixTab.setOpaque(false);
        matrixTab.add(results, BorderLayout.CENTER);
        matrixBody = results;
        welcome.setBorder(Ui.pad(30, 40, 30, 40));
        osertsuite.ui.Untrusted.plain(tabs);
        // A double click on an account's tab renames it.
        tabs.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() != 2) return;
                int at = tabs.indexAtLocation(e.getX(), e.getY());
                if (at < 0) return;
                for (Account a : shown) {
                    BrowserPane pane = panes.get(a.id);
                    if (pane != null && tabs.getComponentAt(at) == pane.component()) { rename(a); return; }
                }
            }
        });

        root.setOpaque(true);
        root.setBackground(Theme.BG);
        root.add(top, BorderLayout.NORTH);
        root.add(tabs, BorderLayout.CENTER);
        arrange();
        rowChosen();
        showArmed();
        showIdentifier();
    }

    /** Give a control the width of the widest text it will show. */
    private static void fixed(JComponent c, String... texts) {
        int widest = 0;
        for (String t : texts) {
            if (c instanceof javax.swing.AbstractButton b) b.setText(t); else if (c instanceof JLabel l) l.setText(t);
            widest = Math.max(widest, c.getPreferredSize().width);
        }
        Dimension d = new Dimension(widest, c.getPreferredSize().height);
        c.setPreferredSize(d);
        c.setMinimumSize(d);
    }

    /** The address as typed, with a scheme, or empty. */
    private String typed() {
        String s = address.getText().trim();
        if (s.isEmpty()) return "";
        return s.contains("://") ? s : "http://" + s;
    }

    /** Enter in the address line. Before Start every browser goes there, so each can be logged in; after it the master's, and the others follow. */
    private void go() {
        String url = typed();
        if (url.isEmpty()) {
            said("Enter a URL.");
            return;
        }
        if (engine.accounts.isEmpty()) {
            engine.open(engine.add(), url);
            engine.open(engine.add(), url);
            said("Sign in to each account, set the scope, then click Start.");
            return;
        }
        if (engine.armed) {
            Account m = engine.master();
            if (m != null) engine.go(m, url);
            return;
        }
        for (Account a : engine.accounts) engine.go(a, url);
    }

    /** Bring a new account's tab to the front once it is there. */
    private void showLater(Account a) {
        SwingUtilities.invokeLater(() -> SwingUtilities.invokeLater(() -> {
            BrowserPane pane = panes.get(a.id);
            if (pane != null && tabs.indexOfComponent(pane.component()) >= 0) tabs.setSelectedComponent(pane.component());
        }));
    }

    private void showArmed() {
        boolean on = engine.armed;
        start.setText(on ? "Stop" : "Start");
        state.setText(on ? "Running" : "Stopped");
        state.setForeground(on ? Ui.ERROR_RED : Theme.TEXT);
    }

    private void widths() {
        if (matrix.getColumnCount() < 3) return;
        matrix.getColumnModel().getColumn(0).setPreferredWidth(50);
        matrix.getColumnModel().getColumn(1).setPreferredWidth(70);
        matrix.getColumnModel().getColumn(2).setPreferredWidth(460);
        for (int i = 3; i < matrix.getColumnCount(); i++) {
            matrix.getColumnModel().getColumn(i).setPreferredWidth(200);
            // An account's name is shown exactly as it is, not set as a caption.
            matrix.getColumnModel().getColumn(i).setHeaderValue(new Exact(matrixModel.getColumnName(i)));
        }
        matrix.getTableHeader().repaint();
    }

    // ---- a tab for each account's browser, at full size, and one for the matrix

    private static final String MATRIX = "Auth matrix";

    /** A place to test as the site map names it: a scheme, a host, and a port when it is not the usual one. */
    private static final String PLACE = "https?://[a-z0-9.\\-\\[\\]:]{1,260}";

    /** Bring the tabs in line with the accounts: one each, in their order, then the matrix. The tab shown stays shown. */
    private void arrange() {
        Component kept = tabs.getSelectedComponent();
        List<Account> all = columns();
        panes.keySet().removeIf(id -> all.stream().noneMatch(a -> a.id.equals(id)));
        tabs.removeAll();
        if (shown.isEmpty()) tabs.addTab("Getting started", welcome);
        for (Account a : all) {
            BrowserPane pane = panes.computeIfAbsent(a.id, id -> new BrowserPane(a, this, a != engine.anonymous));
            tabs.addTab(a.name, pane.component());
        }
        tabs.addTab(MATRIX, matrixTab);
        if (kept != null && tabs.indexOfComponent(kept) >= 0) tabs.setSelectedComponent(kept);
        else tabs.setSelectedIndex(0);
        titles();
    }

    /** Each account's tab says who it is and what the last repeated request gave it, with that result's colour beside it. */
    private void titles() {
        List<Account> all = columns();
        for (Account a : all) {
            BrowserPane pane = panes.get(a.id);
            int at = pane == null ? -1 : tabs.indexOfComponent(pane.component());
            if (at < 0) continue;
            String name = (a.label()) + (a.master ? " (master)" : "");
            Engine.Cell cell = a.latest;
            boolean result = cell != null && cell.verdict != Verdict.PENDING && !a.master;
            // The tab says who the account is and nothing else, so that it keeps its width; the square beside it takes the
            // colour of the last result and is always there.
            String title = name;
            Color tint = result ? strong(cell.verdict) : null;
            if (tabs.getTabComponentAt(at) instanceof JTextField) continue;   // being renamed: left as it is until that is done
            // The tab's own head, as Repeater's tabs have: the name exactly as it is, a mark for the last result, and a cross to remove it.
            TabHead head = heads.computeIfAbsent(a.id, id -> new TabHead(a));
            head.show(title, tint);
            tabs.setTitleAt(at, osertsuite.ui.Untrusted.text(title));
            if (tabs.getTabComponentAt(at) != head) tabs.setTabComponentAt(at, head);
        }
        heads.keySet().removeIf(id -> all.stream().noneMatch(a -> a.id.equals(id)));
        int m = tabs.indexOfComponent(matrixTab);
        if (m >= 0) tabs.setTitleAt(m, engine.rows.isEmpty() ? MATRIX : MATRIX + " (" + engine.rows.size() + ")");
    }

    private final Map<String, TabHead> heads = new java.util.HashMap<>();

    /**
     * What stands on an account's tab: a mark in the colour of its last result, its name, and a cross that removes the
     * account. A click chooses the tab, a double click renames it, and a right click opens what can be done to it.
     */
    @SuppressWarnings("serial")
    private final class TabHead extends JPanel {
        private final JLabel name = osertsuite.ui.Untrusted.plain(new JLabel());
        private final Account account;

        TabHead(Account account) {
            super(new FlowLayout(FlowLayout.LEFT, 5, 0));
            this.account = account;
            setOpaque(false);
            name.setFont(Ui.PLAIN);
            JButton close = new JButton(osertsuite.ui.Glyphs.cross(9, Theme.ICON));
            close.setToolTipText("Remove account");
            close.setBorder(Ui.pad(2, 2, 2, 2));
            close.setContentAreaFilled(false);
            close.setFocusable(false);
            close.addActionListener(e -> { if (account == engine.anonymous) unauthenticated.doClick(); else Panel.this.remove(account); });
            if (account == engine.anonymous) close.setToolTipText("Stop the unauthenticated check");
            add(name);
            add(close);
            java.awt.event.MouseAdapter mouse = new java.awt.event.MouseAdapter() {
                @Override public void mousePressed(java.awt.event.MouseEvent e) { if (!menu(e)) choose(); }
                @Override public void mouseReleased(java.awt.event.MouseEvent e) { menu(e); }
                @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                    if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e) && account != engine.anonymous) rename(account);
                }
            };
            addMouseListener(mouse);
            name.addMouseListener(mouse);
        }

        void show(String title, Color tint) {
            name.setText(title);
            name.setIcon(new Dot(tint));
        }

        private void choose() {
            BrowserPane pane = panes.get(account.id);
            if (pane != null && tabs.indexOfComponent(pane.component()) >= 0) tabs.setSelectedComponent(pane.component());
        }

        private boolean menu(java.awt.event.MouseEvent e) {
            if (!e.isPopupTrigger()) return false;
            choose();
            if (account == engine.anonymous) return true;
            JPopupMenu m = new JPopupMenu();
            item(m, "Rename tab", () -> rename(account));
            JMenuItem master = item(m, "Set as master", () -> makeMaster(account));
            master.setEnabled(!account.master);
            item(m, account.window ? "Show in tab" : "Open in separate window", () -> inWindow(account));
            m.addSeparator();
            item(m, "Remove account", () -> Panel.this.remove(account));
            m.show(e.getComponent(), e.getX(), e.getY());
            return true;
        }

        private JMenuItem item(JPopupMenu m, String text, Runnable then) {
            JMenuItem i = new JMenuItem(text);
            i.addActionListener(e -> then.run());
            m.add(i);
            return i;
        }
    }

    /** A column title that is shown as it is written. */
    private record Exact(String text) {
        @Override public String toString() { return text; }
    }

    /** A small square of a result's colour. */
    private record Dot(Color colour) implements javax.swing.Icon {
        @Override public int getIconWidth() { return 14; }
        @Override public int getIconHeight() { return 14; }
        @Override public void paintIcon(Component c, java.awt.Graphics g, int x, int y) {
            if (colour == null) return;   // no result yet: the place is kept and nothing is drawn, so the tab keeps its width
            g.setColor(colour);
            g.fillRect(x, y, 14, 14);
        }
    }

    /** Every account's page is laid out for the size of the tab that is shown, so that all see the page the same way. */
    @Override public void sized(int width, int height) {
        for (Account a : engine.accounts) a.size(width, height);
        engine.anonymous.size(width, height);
    }

    @Override public void makeMaster(Account a) {
        engine.master(a);
    }

    @Override public void remove(Account a) {
        String name = a.label();
        int answer = JOptionPane.showConfirmDialog(root, "Remove " + name + "? Its browser profile and session will be deleted.",
                "Remove account", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer == JOptionPane.OK_OPTION) engine.remove(a);
    }

    /**
     * Rename an account where its name stands: the tab's label becomes a field, Enter or a click elsewhere keeps what is
     * typed, Escape leaves the name as it was. An empty name gives the account back the name its session says.
     */
    @Override public void rename(Account a) {
        BrowserPane pane = panes.get(a.id);
        int at = pane == null ? -1 : tabs.indexOfComponent(pane.component());
        if (at < 0 || tabs.getTabComponentAt(at) instanceof JTextField) return;
        Component label = tabs.getTabComponentAt(at);
        JTextField field = new JTextField(a.label());
        field.setFont(Ui.PLAIN);
        field.setBorder(javax.swing.BorderFactory.createCompoundBorder(javax.swing.BorderFactory.createLineBorder(Theme.ACCENT), Ui.pad(1, 3, 1, 3)));
        int width = Math.max(120, (label == null ? 0 : label.getPreferredSize().width) + 24);
        field.setPreferredSize(new Dimension(width, field.getPreferredSize().height));
        boolean[] done = { false };
        java.util.function.Consumer<Boolean> finish = keep -> {
            if (done[0]) return;
            done[0] = true;
            if (keep) {
                String name = field.getText().trim();
                if (name.isEmpty()) {
                    a.renamed = false;
                } else {
                    a.name = name.length() > 40 ? name.substring(0, 40) : name;
                    a.renamed = true;
                }
            }
            int now = tabs.indexOfComponent(pane.component());
            if (now >= 0) tabs.setTabComponentAt(now, label);
            accountsChanged();
        };
        field.addActionListener(e -> finish.accept(true));
        field.addFocusListener(new java.awt.event.FocusAdapter() {
            @Override public void focusLost(java.awt.event.FocusEvent e) { finish.accept(true); }
        });
        field.addKeyListener(new java.awt.event.KeyAdapter() {
            @Override public void keyPressed(java.awt.event.KeyEvent e) { if (e.getKeyCode() == java.awt.event.KeyEvent.VK_ESCAPE) finish.accept(false); }
        });
        tabs.setTabComponentAt(at, field);
        field.requestFocusInWindow();
        field.selectAll();
    }

    @Override public void inWindow(Account a) {
        engine.reopen(a, !a.window);
        said(a.window ? "Browser moved back to its tab." : "Browser opened in a separate window.");
    }

    // ---- the engine's news, on any thread

    private String order = "";
    private String names = "";

    @Override public void accountsChanged() {
        if (!accountsQueued.compareAndSet(false, true)) return;
        SwingUtilities.invokeLater(() -> {
            accountsQueued.set(false);
            shown = new ArrayList<>(engine.accounts);
            StringBuilder now = new StringBuilder();
            for (Account a : columns()) now.append(a.id).append('|');
            StringBuilder named = new StringBuilder();
            for (Account a : columns()) named.append(a.master ? '*' : ' ').append(a.label()).append('|');
            // The tabs are made again only when an account comes or goes; a new name changes their titles where they stand.
            if (!now.toString().equals(order)) {
                order = now.toString();
                arrange();
            }
            if (!named.toString().equals(names)) {
                names = named.toString();
                matrixModel.fireTableStructureChanged();
                widths();
                rowChosen();
            }
            for (BrowserPane p : panes.values()) p.refresh();
            titles();
            showArmed();
        });
    }

    /** Whether the newest request is kept chosen as requests arrive: until the tester chooses an earlier one. */
    private boolean following = true;
    private boolean choosing;

    private JComponent matrixBody;
    private javax.swing.JFrame detached;

    /** Move the matrix into a window of its own, or back into its tab. Closing the window brings it back. */
    private void detach(JButton button) {
        if (detached != null) {
            javax.swing.JFrame window = detached;
            detached = null;
            window.dispose();
            matrixTab.removeAll();
            matrixTab.add(matrixBody, BorderLayout.CENTER);
            matrixTab.revalidate();
            matrixTab.repaint();
            button.setText("Detach");
            return;
        }
        javax.swing.JFrame window = new javax.swing.JFrame("Auth matrix - OSERT Suite");
        if (ctx.frame() != null) window.setIconImages(ctx.frame().getIconImages());
        window.setDefaultCloseOperation(javax.swing.WindowConstants.DO_NOTHING_ON_CLOSE);
        window.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) { if (detached != null) detach(button); }
        });
        matrixTab.removeAll();
        JButton attach = Ui.button("Attach", "Bring the matrix back into this tab");
        attach.addActionListener(e -> { if (detached != null) detach(button); });
        JPanel note = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        note.setOpaque(false);
        note.setBorder(Ui.pad(20, 20, 20, 20));
        note.add(Ui.label("Auth matrix is in detached view"));
        note.add(attach);
        matrixTab.add(note, BorderLayout.NORTH);
        matrixTab.revalidate();
        matrixTab.repaint();
        JPanel content = new JPanel(new BorderLayout());
        content.setBackground(Theme.BG);
        content.add(matrixBody, BorderLayout.CENTER);
        window.setContentPane(content);
        window.setSize(1200, 800);
        window.setLocationRelativeTo(root);
        detached = window;
        button.setText("Attach");
        window.setVisible(true);
    }

    /** The request a row of the matrix shows: the newest is the first row. */
    private Engine.Row rowAt(int r) {
        int n = engine.rows.size();
        return r >= 0 && r < n ? engine.rows.get(n - 1 - r) : null;
    }

    @Override public void rowAdded(Engine.Row row) {
        SwingUtilities.invokeLater(() -> {
            if (matrixModel.getRowCount() == 0) return;
            // The table moves its selection down with the row it was on; that move is the table's, not the tester's choice.
            boolean follow = following;
            choosing = true;
            try {
                matrixModel.fireTableRowsInserted(0, 0);
            } finally {
                choosing = false;
            }
            if (follow) chooseNewest();
        });
    }

    private void chooseNewest() {
        if (matrix.getRowCount() == 0) return;
        choosing = true;
        try {
            int column = Math.max(0, matrix.getSelectedColumn());
            matrix.changeSelection(0, column, false, false);
        } finally {
            choosing = false;
        }
        rowChosen();
    }

    @Override public void rowChanged(Engine.Row row) {
        SwingUtilities.invokeLater(() -> {
            int index = engine.rows.indexOf(row);
            int at = index < 0 ? -1 : engine.rows.size() - 1 - index;
            if (at >= 0 && at < matrixModel.getRowCount()) matrixModel.fireTableRowsUpdated(at, at);
            if (at >= 0 && at == matrix.getSelectedRow()) rowChosen();
            for (BrowserPane p : panes.values()) p.refresh();
            titles();
        });
    }

    @Override public void said(String message) {
        String line = message == null || message.isBlank() ? " " : message.replaceAll("\\s*\\n\\s*", " ");
        SwingUtilities.invokeLater(() -> { status.setText(line); status.setToolTipText(line.isBlank() ? null : osertsuite.ui.Untrusted.text(line)); });
    }

    // ---- every account's response to the request chosen

    private void rowChosen() {
        responses.removeAll();
        int r = matrix.getSelectedRow();
        Engine.Row row = rowAt(r);
        List<Account> columns = columns();
        if (row == null || columns.isEmpty()) {
            responses.setLayout(new GridLayout(1, 1));
            JLabel none = Ui.label("Select a request to compare responses.");
            none.setForeground(Theme.MUTED);
            none.setVerticalAlignment(JLabel.TOP);
            responses.add(none);
        } else {
            responses.setLayout(new GridLayout(1, columns.size(), 6, 0));
            for (Account a : columns) responses.add(answer(row, a));
        }
        responses.revalidate();
        responses.repaint();
    }

    private JComponent answer(Engine.Row row, Account a) {
        Engine.Cell cell = row.cells.get(a.id);
        String name = a.label();
        // The name is the application's own text: the label is made empty and told to show what it is given as written.
        JLabel head = osertsuite.ui.Untrusted.plain(new JLabel());
        head.setText(name + ":  " + (cell == null ? "N/A" : cell.verdict.label
                + (cell.status > 0 ? "  (" + cell.status + ", " + String.format(Locale.ROOT, "%,d", cell.length) + " B)" : "")
                + (cell.missing.isBlank() ? "" : "   sent without " + cell.missing + ": the account has none")));
        head.setFont(Ui.BOLD);
        head.setOpaque(true);
        head.setBorder(Ui.pad(4, 8, 4, 8));
        Color tint = cell == null ? null : tint(cell.verdict);
        head.setBackground(tint == null ? Theme.SURFACE : tint);
        head.setForeground(tint == null ? Theme.TEXT : Theme.HIGHLIGHT_TEXT);
        JTextArea text = new JTextArea(cell == null ? "" : requests.isSelected() ? raw(cell.request) : body(cell));
        text.setEditable(false);
        text.setFont(Ui.MONO);
        text.setLineWrap(true);
        text.setCaretPosition(0);
        if (cell != null && cell.request != null) {
            JPopupMenu menu = new JPopupMenu();
            for (String tool : ctx.sinkNames()) {
                JMenuItem item = new JMenuItem("Send to " + tool);
                item.addActionListener(e -> ctx.sendTo(tool, row.service, cell.request, cell.response, "as " + name));
                menu.add(item);
            }
            text.setComponentPopupMenu(menu);
        }
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.add(head, BorderLayout.NORTH);
        p.add(Ui.scroll(text), BorderLayout.CENTER);
        return p;
    }

    private static final int MOST_SHOWN = 200_000;

    private static String raw(HttpMessage m) {
        if (m == null) return "";
        byte[] all = m.raw();
        return Bytes.str(all.length > MOST_SHOWN ? java.util.Arrays.copyOf(all, MOST_SHOWN) : all);
    }

    /** What the account received: the status line, then the body, set out when it is JSON. */
    private static String body(Engine.Cell cell) {
        if (cell.response == null) return cell.error.isBlank() ? "" : cell.error;
        String text = cell.response.bodyText();
        if (text.length() > MOST_SHOWN) text = text.substring(0, MOST_SHOWN);
        String trimmed = text.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                StringBuilder out = new StringBuilder();
                pretty(JsonValue.parse(trimmed), 0, out);
                text = out.toString();
            } catch (RuntimeException ignored) {
                // Not JSON after all: shown as it came.
            }
        }
        return cell.response.startLine() + "\n\n" + text;
    }

    private static void pretty(JsonValue v, int depth, StringBuilder out) {
        String pad = "  ".repeat(depth + 1);
        if (v.isObject() && !v.keys().isEmpty()) {
            out.append("{\n");
            int i = 0;
            for (String key : v.keys()) {
                out.append(pad).append(osertsuite.core.Json.quote(key)).append(": ");
                pretty(v.get(key), depth + 1, out);
                out.append(++i < v.keys().size() ? ",\n" : "\n");
            }
            out.append("  ".repeat(depth)).append('}');
        } else if (v.isArray() && !v.asArray().isEmpty()) {
            out.append("[\n");
            int i = 0;
            for (JsonValue item : v.asArray()) {
                out.append(pad);
                pretty(item, depth + 1, out);
                out.append(++i < v.asArray().size() ? ",\n" : "\n");
            }
            out.append("  ".repeat(depth)).append(']');
        } else {
            out.append(v.raw());
        }
    }

    // ---- settings

    private void settings() {
        JCheckBox sync = Ui.check("Sync navigation to the master", engine.sync);
        JCheckBox pageLoads = Ui.check("Replay page loads", engine.pageLoads);
        JCheckBox skip = Ui.check("Skip duplicate requests", engine.skipRepeats);
        JCheckBox safe = Ui.check("Safe methods only (GET, HEAD, OPTIONS)", engine.safeOnly);
        JCheckBox follow = Ui.check("Follow redirects", engine.followRedirects);
        JPanel body = Ui.vbox(sync, pageLoads, skip, safe, follow);
        body.setBorder(Ui.pad(4, 4, 4, 4));
        if (JOptionPane.showConfirmDialog(root, body, "Settings", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        engine.sync = sync.isSelected();
        engine.pageLoads = pageLoads.isSelected();
        engine.skipRepeats = skip.isSelected();
        engine.safeOnly = safe.isSelected();
        engine.followRedirects = follow.isSelected();
    }

    // ---- scope: the hosts tested, and on each the headers that carry the session

    /** The part of a host that names the site: its last two labels, or the whole of an address or a single name. */
    private static String site(String place) {
        String host = place.replaceFirst("^https?://", "").replaceFirst(":[0-9]+$", "");
        if (host.matches("[0-9.]+") || host.indexOf('.') < 0) return host;
        String[] part = host.split("\\.");
        return part[part.length - 2] + "." + part[part.length - 1];
    }

    private void scope() {
        List<String> seenHosts = new ArrayList<>();   // left: known to the suite, not in scope
        List<String> hosts = new ArrayList<>();       // right: in scope, by place (empty for a scope entry that names no one place)
        List<String> labels = new ArrayList<>();      // right: each row as it is shown
        List<String[]> headers = new ArrayList<>();   // lower-case name, name as written, "Yes" when the accounts' values differ
        Map<String, int[]> history = engine.historyHosts();

        javax.swing.JRadioButton target = Ui.radio("Use suite scope [defined in Target tab]", engine.suiteScope);
        javax.swing.JRadioButton custom = Ui.radio("Use custom scope", !engine.suiteScope);
        javax.swing.ButtonGroup source = new javax.swing.ButtonGroup();
        source.add(target);
        source.add(custom);
        JTextField filter = Ui.field("", 18);
        filter.setToolTipText("Show only the entries that contain this text");
        JTextField manual = Ui.field("", 18);
        manual.setToolTipText("An address that is not in the list yet, such as https://api.example.com or 127.0.0.1:8000");
        JButton addManual = Ui.button("Add host");
        JButton add = Ui.button("Add >");
        JButton remove = Ui.button("< Remove");
        Ui.sameSize(add, remove);

        @SuppressWarnings("serial")
        AbstractTableModel seenModel = new AbstractTableModel() {
            @Override public int getRowCount() { return seenHosts.size(); }
            @Override public int getColumnCount() { return 3; }
            @Override public String getColumnName(int c) { return c == 0 ? "Host" : c == 1 ? "Requests" : "Session"; }
            @Override public Object getValueAt(int r, int c) {
                String host = seenHosts.get(r);
                if (c == 0) return host;
                Engine.HostRule rule;
                synchronized (engine.hostRules) { rule = engine.hostRules.get(host); }
                int[] known = history.get(host);
                int requests = Math.max(rule == null ? 0 : rule.requests.get(), known == null ? 0 : known[0]);
                boolean session = (rule != null && rule.carriesSession) || (known != null && known[1] == 1);
                return c == 1 ? String.valueOf(requests) : session ? "Yes" : "";
            }
        };
        JTable seenTable = new JTable(seenModel);
        Ui.styleTable(seenTable);
        Ui.setWidths(seenTable, 250, 70, 60);

        @SuppressWarnings("serial")
        AbstractTableModel hostModel = new AbstractTableModel() {
            @Override public int getRowCount() { return hosts.size(); }
            @Override public int getColumnCount() { return 1; }
            @Override public String getColumnName(int c) { return engine.suiteScope ? "Suite scope" : "Host"; }
            @Override public Object getValueAt(int r, int c) { return labels.get(r); }
        };
        JTable hostTable = new JTable(hostModel);
        Ui.styleTable(hostTable);
        hostTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);

        String[] current = { "" };   // the place in scope whose session headers are shown
        Account master = engine.master();
        @SuppressWarnings("serial")
        AbstractTableModel headerModel = new AbstractTableModel() {
            @Override public int getRowCount() { return headers.size(); }
            @Override public int getColumnCount() { return 4; }
            @Override public String getColumnName(int c) { return c == 0 ? "Replace" : c == 1 ? "Header" : c == 2 ? "Value (master)" : "Differs between accounts"; }
            @Override public Class<?> getColumnClass(int c) { return c == 0 ? Boolean.class : String.class; }
            @Override public boolean isCellEditable(int r, int c) { return c == 0 && !current[0].isEmpty(); }
            @Override public Object getValueAt(int r, int c) {
                String[] h = headers.get(r);
                Engine.HostRule rule = current[0].isEmpty() ? null : engine.rule(current[0]);
                if (c == 0) return rule != null && rule.session.contains(h[0]);
                if (c == 1) return h[1];
                if (c == 3) return h[2];
                String v = master == null ? null : "cookie".equals(h[0]) ? master.cookies(current[0] + "/") : master.sent(current[0], h[0]);
                return v == null ? "" : Ui.truncate(v, 70);
            }
            @Override public void setValueAt(Object v, int r, int c) {
                Engine.HostRule rule = current[0].isEmpty() ? null : engine.rule(current[0]);
                if (rule == null || c != 0) return;
                if (Boolean.TRUE.equals(v)) rule.session.add(headers.get(r)[0]); else rule.session.remove(headers.get(r)[0]);
            }
        };
        JTable headerTable = new JTable(headerModel);
        Ui.styleTable(headerTable);
        Ui.setWidths(headerTable, 70, 220, 430, 180);
        JLabel chosenPlace = Ui.bold("Session headers");
        JLabel note = Ui.label(" ");
        note.setForeground(Theme.MUTED);

        // The headers the master sent to the place chosen on the right. Those that are ticked come first, then Cookie and
        // Authorization, then those whose value differs between the accounts' own browsers, then the rest.
        Runnable listHeaders = () -> {
            headers.clear();
            int at = hostTable.getSelectedRow();
            String place = at < 0 || at >= hosts.size() ? "" : hosts.get(at);
            current[0] = place;
            Engine.HostRule rule = place.isEmpty() ? null : engine.rule(place);
            if (rule != null) {
                java.util.TreeMap<String, String> sent = new java.util.TreeMap<>(rule.seen);
                sent.putIfAbsent("cookie", "Cookie");
                sent.putIfAbsent("authorization", "Authorization");
                for (String lower : rule.session) sent.putIfAbsent(lower, named(lower));
                List<String[]> first = new ArrayList<>(), differing = new ArrayList<>(), own = new ArrayList<>(), usual = new ArrayList<>();
                for (Map.Entry<String, String> e : sent.entrySet()) {
                    String lower = e.getKey();
                    if (Engine.WRITTEN_ANEW.contains(lower)) continue;
                    boolean differs = engine.differs(place, lower);
                    String[] row = { lower, e.getValue(), differs ? "Yes" : "" };
                    if (lower.equals("cookie") || lower.equals("authorization") || rule.session.contains(lower)) first.add(row);
                    else if (differs) differing.add(row);
                    else if (Engine.NOT_SESSION.contains(lower)) usual.add(row);
                    else own.add(row);
                }
                headers.addAll(first);
                headers.addAll(differing);
                headers.addAll(own);
                headers.addAll(usual);
            }
            chosenPlace.setText(place.isEmpty() ? (at >= 0 ? "Session headers: this scope entry names no single place" : "Session headers: select a place in scope")
                    : "Session headers for " + place);
            headerModel.fireTableDataChanged();
        };
        Runnable list = () -> {
            hosts.clear();
            labels.clear();
            seenHosts.clear();
            String want = filter.getText().trim().toLowerCase(Locale.ROOT);
            java.util.Set<String> sites = new java.util.HashSet<>();
            if (engine.suiteScope) {
                // The suite scope as it is written in Target, entry by entry, whether or not the master has been there yet.
                for (String[] entry : engine.targetScope()) {
                    labels.add(entry[0]);
                    hosts.add(entry[1]);
                }
                // What has been met and is not in the suite scope is still shown, so that it is seen what Target could be given.
                synchronized (engine.hostRules) {
                    for (Map.Entry<String, Engine.HostRule> e : engine.hostRules.entrySet()) {
                        Engine.HostRule r = e.getValue();
                        boolean in = !r.sample.isEmpty() && engine.inScope(r.sample);
                        if (!in && !hosts.contains(e.getKey()) && (want.isEmpty() || e.getKey().contains(want))) seenHosts.add(e.getKey());
                    }
                }
                for (String host : history.keySet())
                    if (!hosts.contains(host) && !seenHosts.contains(host) && (want.isEmpty() || host.contains(want))) seenHosts.add(host);
            } else {
                synchronized (engine.hostRules) {
                    for (Map.Entry<String, Engine.HostRule> e : engine.hostRules.entrySet()) {
                        if (e.getValue().inScope) { hosts.add(e.getKey()); sites.add(site(e.getKey())); }
                        else if (want.isEmpty() || e.getKey().contains(want)) seenHosts.add(e.getKey());
                    }
                }
                for (String host : history.keySet())
                    if (!hosts.contains(host) && !seenHosts.contains(host) && (want.isEmpty() || host.contains(want))) seenHosts.add(host);
                java.util.Collections.sort(hosts);
                labels.addAll(hosts);
            }
            Map<String, int[]> rank = new java.util.HashMap<>();   // per host: carries a session, requests
            synchronized (engine.hostRules) {
                for (String host : seenHosts) {
                    Engine.HostRule r = engine.hostRules.get(host);
                    int[] known = history.get(host);
                    rank.put(host, new int[] { (r != null && r.carriesSession) || (known != null && known[1] == 1) ? 1 : 0,
                            Math.max(r == null ? 0 : r.requests.get(), known == null ? 0 : known[0]) });
                }
            }
            seenHosts.sort((x, y) -> {
                boolean ra = sites.contains(site(x)), rb = sites.contains(site(y));
                if (ra != rb) return ra ? -1 : 1;
                int[] a = rank.get(x), b = rank.get(y);
                if (a[0] != b[0]) return b[0] - a[0];
                return a[1] != b[1] ? b[1] - a[1] : x.compareTo(y);
            });
            boolean own = !engine.suiteScope;
            for (JComponent c : new JComponent[] { manual, addManual, add, remove }) c.setEnabled(own);
            note.setText(engine.suiteScope
                    ? (engine.targetScopeSet() ? "In scope: the suite scope, as set in Target. Hosts on the left are outside it; add them to the scope in Target."
                                               : "The suite scope is empty: set one in Target.")
                    : "Hosts from the site map and from the master's browser are on the left. Requests to the hosts on the right are replayed for every account.");
            String kept = current[0];
            seenModel.fireTableDataChanged();
            hostModel.fireTableStructureChanged();
            int again = kept.isEmpty() ? -1 : hosts.indexOf(kept);
            if (again < 0 && !hosts.isEmpty()) again = 0;
            if (again >= 0) hostTable.setRowSelectionInterval(again, again);
            listHeaders.run();
        };
        hostTable.getSelectionModel().addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) listHeaders.run(); });
        java.util.function.Consumer<List<String>> take = names -> {
            String last = "";
            for (String host : names) {
                if (!host.matches(PLACE)) continue;
                Engine.HostRule r = engine.rule(host);
                if (r != null) { r.inScope = true; last = host; engine.learn(host); }
            }
            list.run();
            int added = hosts.indexOf(last);
            if (added >= 0) hostTable.setRowSelectionInterval(added, added);
        };
        Runnable addChosen = () -> {
            List<String> names = new ArrayList<>();
            for (int r : seenTable.getSelectedRows()) if (r < seenHosts.size()) names.add(seenHosts.get(r));
            take.accept(names);
        };
        target.addActionListener(e -> { engine.suiteScope = true; list.run(); });
        custom.addActionListener(e -> { engine.suiteScope = false; list.run(); });
        filter.getDocument().addDocumentListener(new Changed(list));
        add.addActionListener(e -> addChosen.run());
        addManual.addActionListener(e -> {
            String place = Account.typed(manual.getText());
            if (place.isEmpty()) return;
            take.accept(List.of(place));
            manual.setText("");
        });
        manual.addActionListener(e -> addManual.doClick());
        Runnable removeChosen = () -> {
            int r = hostTable.getSelectedRow();
            if (r < 0 || r >= hosts.size() || engine.suiteScope) return;
            Engine.HostRule rule = engine.rule(hosts.get(r));
            if (rule != null) rule.inScope = false;
            list.run();
        };
        remove.addActionListener(e -> removeChosen.run());
        seenTable.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) { if (e.getClickCount() == 2 && !engine.suiteScope) addChosen.run(); }
        });
        hostTable.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) { if (e.getClickCount() == 2) removeChosen.run(); }
        });

        JScrollPane seenScroll = Ui.scroll(seenTable);
        seenScroll.setPreferredSize(new Dimension(400, 190));
        JScrollPane hostScroll = Ui.scroll(hostTable);
        hostScroll.setPreferredSize(new Dimension(400, 190));
        JScrollPane headerScroll = Ui.scroll(headerTable);
        headerScroll.setPreferredSize(new Dimension(920, 180));
        JPanel left = new JPanel(new BorderLayout(0, 6));
        left.add(Ui.row(Ui.bold("Hosts"), Ui.label("Filter:"), filter), BorderLayout.NORTH);
        left.add(seenScroll, BorderLayout.CENTER);
        left.add(Ui.row(manual, addManual), BorderLayout.SOUTH);
        JPanel middle = new JPanel(new java.awt.GridBagLayout());
        middle.add(Ui.buttonColumn(add, remove));
        JPanel right = new JPanel(new BorderLayout(0, 6));
        right.add(Ui.bold("In scope"), BorderLayout.NORTH);
        right.add(hostScroll, BorderLayout.CENTER);
        JPanel lists = new JPanel(new BorderLayout(10, 0));
        lists.add(left, BorderLayout.WEST);
        lists.add(middle, BorderLayout.CENTER);
        lists.add(right, BorderLayout.EAST);
        JPanel upper = new JPanel(new BorderLayout(0, 8));
        upper.add(Ui.vbox(target, custom, note), BorderLayout.NORTH);
        upper.add(lists, BorderLayout.CENTER);
        JPanel lower = new JPanel(new BorderLayout(0, 6));
        lower.add(Ui.vbox(chosenPlace,
                Ui.label("A request to this place is the master's with the ticked headers replaced by each account's own, or removed when it has none. Unticked headers are sent as the master sent them.")), BorderLayout.NORTH);
        lower.add(headerScroll, BorderLayout.CENTER);
        JPanel body = new JPanel(new BorderLayout(0, 14));
        body.add(upper, BorderLayout.NORTH);
        body.add(lower, BorderLayout.CENTER);
        list.run();
        JOptionPane.showOptionDialog(root, body, "Scope", JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, new Object[] { "Close" }, "Close");
    }

    /** A header's usual spelling, for one that is set but has not been seen. */
    private static String named(String lower) {
        return "cookie".equals(lower) ? "Cookie" : "authorization".equals(lower) ? "Authorization" : lower;
    }

    private void pickIdentifier() {
        Account a = engine.master();
        if (a == null || !a.open()) {
            JOptionPane.showMessageDialog(root, "The master browser is not running.", "Select identifier", JOptionPane.PLAIN_MESSAGE);
            return;
        }
        List<String[]> found = engine.candidates(a);
        if (found.isEmpty()) {
            JOptionPane.showMessageDialog(root, "No token or cookies found for the master. Sign in first.", "Select identifier", JOptionPane.PLAIN_MESSAGE);
            return;
        }
        String[][] data = found.toArray(new String[0][]);
        JTable table = new JTable(data, new String[] { "Source", "Name", "Value (master)" }) {
            private static final long serialVersionUID = 1L;
            @Override public boolean isCellEditable(int row, int column) { return false; }
        };
        Ui.styleTable(table);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        Ui.setWidths(table, 100, 200, 360);
        JScrollPane scroll = Ui.scroll(table);
        scroll.setPreferredSize(new Dimension(680, 300));
        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.add(Ui.label("Select the value that identifies the account."), BorderLayout.NORTH);
        body.add(scroll, BorderLayout.CENTER);
        int answer = JOptionPane.showConfirmDialog(root, body, "Select identifier", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        int row = table.getSelectedRow();
        if (answer != JOptionPane.OK_OPTION || row < 0) return;
        engine.identifier = new Engine.Identifier("Cookie".equals(data[row][0]), data[row][1]);
        showIdentifier();
        said("Identifier: " + (engine.identifier.cookie() ? "cookie " : "token claim ") + engine.identifier.key());
        engine.refresh();
    }

    private void showIdentifier() {
        Engine.Identifier by = engine.identifier;
        String text = by == null ? "Select the token claim or cookie that identifies each account. None selected."
                : "Accounts are identified by the " + (by.cookie() ? "cookie " : "token claim ") + by.key() + ".";
        identifierButton.setToolTipText(osertsuite.ui.Untrusted.text(text));
    }

    // ---- export

    private void export() {
        if (engine.rows.isEmpty()) {
            said("Nothing to export.");
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Export the matrix");
        FileNameExtensionFilter html = new FileNameExtensionFilter("HTML report (*.html)", "html");
        FileNameExtensionFilter csv = new FileNameExtensionFilter("CSV (*.csv)", "csv");
        FileNameExtensionFilter json = new FileNameExtensionFilter("JSON (*.json)", "json");
        chooser.setAcceptAllFileFilterUsed(false);
        chooser.addChoosableFileFilter(html);
        chooser.addChoosableFileFilter(csv);
        chooser.addChoosableFileFilter(json);
        chooser.setFileFilter(html);
        chooser.setSelectedFile(new File("authorisation-matrix.html"));
        if (chooser.showSaveDialog(root) != JFileChooser.APPROVE_OPTION) return;
        String kind = chooser.getFileFilter() == csv ? "csv" : chooser.getFileFilter() == json ? "json" : "html";
        File file = chooser.getSelectedFile();
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        file = new File(file.getParentFile(), (dot > 0 ? name.substring(0, dot) : name) + "." + kind);
        if (file.exists() && JOptionPane.showConfirmDialog(root, file.getName() + " already exists. Overwrite?", "Export the matrix",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
        List<Account> accounts = columns();
        List<Engine.Row> rows = new ArrayList<>(engine.rows);
        try {
            String text = switch (kind) {
                case "csv" -> Export.csv(accounts, rows);
                case "json" -> Export.json(accounts, rows);
                default -> Export.html(accounts, rows);
            };
            Files.writeString(file.toPath(), text, StandardCharsets.UTF_8);
            said("Exported " + rows.size() + " requests to " + file.getAbsolutePath());
        } catch (IOException e) {
            said("Export failed: " + e.getMessage());
        }
    }

    // ---- what a project keeps

    java.util.HashMap<String, Object> state() {
        java.util.HashMap<String, Object> s = new java.util.HashMap<>();
        ArrayList<String> rules = new ArrayList<>();
        synchronized (engine.hostRules) {
            // Each place with the headers chosen for it. A place that is not in scope is kept too when its headers were set,
            // for the suite scope, whose places are not chosen here.
            for (Map.Entry<String, Engine.HostRule> e : engine.hostRules.entrySet()) {
                Engine.HostRule r = e.getValue();
                boolean usual = r.session.equals(Set.of("cookie", "authorization"));
                if (r.inScope || !usual) rules.add(e.getKey() + (r.inScope ? " in " : " out ") + String.join(",", new java.util.TreeSet<>(r.session)));
            }
        }
        s.put("places", rules);
        s.put("unauthenticated", engine.unauthenticated);
        s.put("suiteScope", engine.suiteScope);
        s.put("address", address.getText());
        s.put("sync", engine.sync);
        s.put("pageLoads", engine.pageLoads);
        s.put("safeOnly", engine.safeOnly);
        s.put("skipRepeats", engine.skipRepeats);
        s.put("follow", engine.followRedirects);
        Engine.Identifier by = engine.identifier;
        if (by != null) s.put("identifier", (by.cookie() ? "cookie " : "claim ") + by.key());
        ArrayList<String> list = new ArrayList<>();
        for (Account a : engine.accounts) list.add(a.id + (a.master ? " master" : " user") + (a.renamed ? "+ " : " ") + a.name);
        s.put("accounts", list);
        return s;
    }

    void restore(java.util.Map<?, ?> s) {
        if (s.get("suiteScope") instanceof Boolean v) engine.suiteScope = v;
        if (s.get("places") instanceof List<?> list) for (Object o : list) {
            if (!(o instanceof String line)) continue;
            String[] part = line.split(" ", 3);
            if (part.length < 2 || !part[0].matches(PLACE)) continue;
            Engine.HostRule r = engine.rule(part[0]);
            if (r == null) continue;
            r.inScope = "in".equals(part[1]);
            r.session.clear();
            if (part.length == 3) for (String name : part[2].split(",")) if (name.matches("[a-z0-9!#$%&'*+.^_`|~-]{1,80}")) r.session.add(name);
        }
        if (s.get("unauthenticated") instanceof Boolean v) engine.unauthenticated = v;
        if (s.get("accounts") instanceof List<?> list) for (Object o : list) {
            if (!(o instanceof String line)) continue;
            String[] part = line.split(" ", 3);
            if (part.length != 3) continue;
            Account a = engine.restore(part[0], part[2], part[1].startsWith("master"));
            if (a != null) a.renamed = part[1].endsWith("+");
        }
        Object at = s.get("address");
        SwingUtilities.invokeLater(() -> { if (at instanceof String v) address.setText(v); showIdentifier(); unauthenticated.setSelected(engine.unauthenticated); });
        accountsChanged();
    }

    // ---- the matrix

    @SuppressWarnings("serial")
    private final class MatrixModel extends AbstractTableModel {
        @Override public int getRowCount() { return engine.rows.size(); }
        @Override public int getColumnCount() { return 3 + columns().size(); }
        @Override public String getColumnName(int c) {
            if (c == 0) return "#";
            if (c == 1) return "Method";
            if (c == 2) return "URL";
            List<Account> columns = columns();
            if (c - 3 >= columns.size()) return "";
            Account a = columns.get(c - 3);
            return a.label() + (a.master ? " (master)" : "");
        }
        @Override public Object getValueAt(int r, int c) {
            Engine.Row row = rowAt(r);
            if (row == null) return "";
            if (c == 0) return row.number;
            if (c == 1) return row.request.method;
            if (c == 2) return row.request.url;
            List<Account> columns = columns();
            if (c - 3 >= columns.size()) return "";
            Engine.Cell cell = row.cells.get(columns.get(c - 3).id);
            return cell == null ? "" : cell;
        }
    }

    /** The colour of a verdict on an account's tab: strong, so that a small mark is read at a glance. */
    static Color strong(Verdict v) {
        return switch (v) {
            case SAME -> Ui.SEV_HIGH;
            case SIMILAR -> Ui.SEV_MEDIUM;
            case DIFFERENT -> Theme.OK;
            default -> null;
        };
    }

    private record Changed(Runnable then) implements javax.swing.event.DocumentListener {
        @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { then.run(); }
        @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { then.run(); }
        @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { then.run(); }
    }

    /** The tint of each verdict, from the suite's own theme so that it holds in every theme. */
    static Color tint(Verdict v) {
        return switch (v) {
            case SAME -> Theme.DIFF_DELETED;
            case SIMILAR -> Theme.HIGHLIGHT;
            case DIFFERENT -> Theme.DIFF_ADDED;
            case BASELINE -> Theme.DIFF_MODIFIED;
            default -> null;
        };
    }

    /**
     * A result drawn in three columns that stand at the same place in every cell: the verdict, the status, and the length
     * set against the right edge. Results of different wording then line up down a column and across a row.
     */
    @SuppressWarnings("serial")
    private static final class CellRenderer extends DefaultTableCellRenderer {
        private Engine.Cell cell;

        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus, int row, int column) {
            cell = value instanceof Engine.Cell c ? c : null;
            Color tint = cell == null ? null : tint(cell.verdict);
            super.getTableCellRendererComponent(table, cell == null ? value : "", selected && tint == null, focus && tint == null, row, column);
            setToolTipText(cell == null ? null : osertsuite.ui.Untrusted.text(!cell.error.isBlank() ? cell.error
                    : !cell.missing.isBlank() ? "Sent without " + cell.missing + ": the account has none"
                    : cell.identity.isBlank() ? null : "Sent as " + cell.identity));
            if (tint != null) {
                setBackground(tint);
                setForeground(Theme.HIGHLIGHT_TEXT);
            } else if (!selected) {
                setBackground(table.getBackground());
                setForeground(table.getForeground());
            }
            return this;
        }

        @Override protected void paintComponent(java.awt.Graphics g) {
            super.paintComponent(g);
            if (cell == null) return;
            java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
            g2.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setFont(getFont());
            g2.setColor(getForeground());
            java.awt.FontMetrics fm = g2.getFontMetrics();
            int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
            int pad = 8;
            int status = pad + fm.stringWidth("Different") + 14;
            g2.drawString(cell.verdict.label, pad, y);
            if (cell.status > 0) {
                g2.drawString(String.valueOf(cell.status), status, y);
                String length = String.format(Locale.ROOT, "%,d B", cell.length);
                g2.drawString(length, Math.max(status + fm.stringWidth("000") + 10, getWidth() - pad - fm.stringWidth(length)), y);
            }
            g2.dispose();
        }
    }
}
