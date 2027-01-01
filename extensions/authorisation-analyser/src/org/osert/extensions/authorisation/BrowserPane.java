package org.osert.extensions.authorisation;

import osertsuite.ui.Theme;
import osertsuite.ui.Ui;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.util.Locale;

/**
 * One account's browser as it is seen in the tab: a heading with who it is and what the last repeated request gave,
 * and under it the page itself, drawn as the browser draws it and given the mouse and the keyboard.
 */
final class BrowserPane {

    /** What a pane asks of the panel that holds it. */
    interface Owner {
        void makeMaster(Account a);
        void remove(Account a);
        void inWindow(Account a);
        void rename(Account a);
        /** The page area of the tab shown has this size. */
        void sized(int width, int height);
    }

    final Account account;
    private final JPanel root = new JPanel(new BorderLayout());
    private final JLabel where = Ui.label("");
    private final View view;
    private final Owner owner;
    private volatile BufferedImage image;

    BrowserPane(Account account, Owner owner) {
        this(account, owner, true);
    }

    /** @param actions whether the pane offers what is done to an account: renaming it, making it the master, removing it */
    BrowserPane(Account account, Owner owner, boolean actions) {
        this.account = account;
        this.owner = owner;
        this.view = new View();
        // One button holds what is done to the account, so that even a narrow pane shows who it is and its last result.
        javax.swing.JPopupMenu menu = new javax.swing.JPopupMenu();
        item(menu, "Rename", () -> owner.rename(account));
        javax.swing.JMenuItem makeMaster = item(menu, "Set as master", () -> owner.makeMaster(account));
        javax.swing.JMenuItem inWindow = item(menu, "Open in separate window", () -> owner.inWindow(account));
        menu.addSeparator();
        item(menu, "Remove account", () -> owner.remove(account));
        JButton more = Ui.button("Menu", "Account actions");
        more.addActionListener(e -> {
            makeMaster.setEnabled(!account.master);
            inWindow.setText(account.window ? "Show in tab" : "Open in separate window");
            menu.show(more, 0, more.getHeight());
        });

        // A browser's own bar: back, forward, reload, where it is, and the menu. Who the account is stands on its tab.
        JButton back = Ui.button("<", "Back");
        JButton forward = Ui.button(">", "Forward");
        JButton reload = Ui.button("Reload");
        back.addActionListener(e -> account.history(-1));
        forward.addActionListener(e -> account.history(1));
        reload.addActionListener(e -> account.history(0));
        where.setForeground(Theme.TEXT);
        where.setBorder(Ui.pad(0, 8, 0, 8));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        left.setOpaque(false);
        left.add(back);
        left.add(forward);
        left.add(reload);
        JPanel head = new JPanel(new BorderLayout(4, 0));
        head.setOpaque(true);
        head.setBackground(Theme.SURFACE);
        head.setBorder(Ui.pad(4, 6, 4, 6));
        head.add(left, BorderLayout.WEST);
        head.add(where, BorderLayout.CENTER);
        if (actions) head.add(more, BorderLayout.EAST);

        root.add(head, BorderLayout.NORTH);
        root.add(view, BorderLayout.CENTER);
        account.screen(img -> { image = img; view.repaint(); });
        refresh();
    }

    JComponent component() {
        return root;
    }

    private static javax.swing.JMenuItem item(javax.swing.JPopupMenu menu, String text, Runnable then) {
        javax.swing.JMenuItem i = new javax.swing.JMenuItem(text);
        i.addActionListener(e -> then.run());
        menu.add(i);
        return i;
    }

    /** Show the account's name, address and latest result as they are now. On the event thread. */
    void refresh() {
        String session = account.session();
        where.setText(account.url + ("Live".equals(session) ? "" : "      (" + session.toLowerCase(Locale.ROOT) + ")"));
        where.setToolTipText(osertsuite.ui.Untrusted.text(account.url));
        view.repaint();
    }

    /** The page: its picture, and the mouse and keyboard passed on to it. */
    @SuppressWarnings("serial")
    private final class View extends JComponent {
        private final Timer sized = new Timer(200, e -> { if (isShowing() && getWidth() > 0) owner.sized(getWidth(), getHeight()); });

        View() {
            setFocusable(true);
            setFocusTraversalKeysEnabled(false);   // Tab goes to the page, not to the next control of the suite
            setMinimumSize(new Dimension(120, 90));
            sized.setRepeats(false);
            addComponentListener(new ComponentAdapter() {
                @Override public void componentResized(ComponentEvent e) { sized.restart(); }
                @Override public void componentShown(ComponentEvent e) { sized.restart(); }
            });
            MouseAdapter mouse = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) { requestFocusInWindow(); send("mousePressed", e); }
                @Override public void mouseReleased(MouseEvent e) { send("mouseReleased", e); }
                @Override public void mouseMoved(MouseEvent e) { send("mouseMoved", e); }
                @Override public void mouseDragged(MouseEvent e) { send("mouseMoved", e); }
                @Override public void mouseWheelMoved(MouseWheelEvent e) {
                    int amount = (int) Math.round(e.getPreciseWheelRotation() * 100);
                    account.wheel(px(e.getX(), true), px(e.getY(), false), e.isShiftDown() ? amount : 0, e.isShiftDown() ? 0 : amount, modifiers(e));
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            addMouseWheelListener(mouse);
            addKeyListener(new KeyAdapter() {
                @Override public void keyPressed(KeyEvent e) { pressed(e); e.consume(); }
                @Override public void keyReleased(KeyEvent e) { released(e); e.consume(); }
                @Override public void keyTyped(KeyEvent e) { typed(e); e.consume(); }
            });
            addFocusListener(new java.awt.event.FocusAdapter() {
                @Override public void focusGained(java.awt.event.FocusEvent e) { repaint(); }
                @Override public void focusLost(java.awt.event.FocusEvent e) { repaint(); }
            });
        }

        /** A place in the pane as the place in the page's picture it shows. */
        private int px(int at, boolean across) {
            BufferedImage img = image;
            int shown = across ? getWidth() : getHeight();
            if (img == null || shown <= 0) return at;
            return Math.round(at * (float) (across ? img.getWidth() : img.getHeight()) / shown);
        }

        private int modifiers(InputEvent e) {
            return (e.isAltDown() ? 1 : 0) | (e.isControlDown() ? 2 : 0) | (e.isMetaDown() ? 4 : 0) | (e.isShiftDown() ? 8 : 0);
        }

        private void send(String type, MouseEvent e) {
            int on = e.getModifiersEx();
            int held = ((on & InputEvent.BUTTON1_DOWN_MASK) != 0 ? 1 : 0) | ((on & InputEvent.BUTTON3_DOWN_MASK) != 0 ? 2 : 0)
                    | ((on & InputEvent.BUTTON2_DOWN_MASK) != 0 ? 4 : 0);
            String button = switch (e.getButton()) {
                case MouseEvent.BUTTON1 -> "left";
                case MouseEvent.BUTTON2 -> "middle";
                case MouseEvent.BUTTON3 -> "right";
                default -> (held & 1) != 0 ? "left" : "none";
            };
            account.mouse(type, px(e.getX(), true), px(e.getY(), false), button, held, "mouseMoved".equals(type) ? 0 : Math.max(1, e.getClickCount()), modifiers(e));
        }

        /** The keys that type nothing: each by the name, the code and the number a page knows it by. */
        private static String[] named(int code) {
            return switch (code) {
                case KeyEvent.VK_ENTER -> new String[] { "Enter", "Enter", "13" };
                case KeyEvent.VK_BACK_SPACE -> new String[] { "Backspace", "Backspace", "8" };
                case KeyEvent.VK_TAB -> new String[] { "Tab", "Tab", "9" };
                case KeyEvent.VK_ESCAPE -> new String[] { "Escape", "Escape", "27" };
                case KeyEvent.VK_DELETE -> new String[] { "Delete", "Delete", "46" };
                case KeyEvent.VK_LEFT -> new String[] { "ArrowLeft", "ArrowLeft", "37" };
                case KeyEvent.VK_UP -> new String[] { "ArrowUp", "ArrowUp", "38" };
                case KeyEvent.VK_RIGHT -> new String[] { "ArrowRight", "ArrowRight", "39" };
                case KeyEvent.VK_DOWN -> new String[] { "ArrowDown", "ArrowDown", "40" };
                case KeyEvent.VK_HOME -> new String[] { "Home", "Home", "36" };
                case KeyEvent.VK_END -> new String[] { "End", "End", "35" };
                case KeyEvent.VK_PAGE_UP -> new String[] { "PageUp", "PageUp", "33" };
                case KeyEvent.VK_PAGE_DOWN -> new String[] { "PageDown", "PageDown", "34" };
                default -> null;
            };
        }

        private void pressed(KeyEvent e) {
            boolean command = e.isControlDown() || e.isMetaDown();
            if (command && e.getKeyCode() == KeyEvent.VK_V) {
                try {
                    Object text = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
                    account.type(String.valueOf(text));
                } catch (Exception ignored) {
                    // Nothing on the clipboard that is text.
                }
                return;
            }
            if (command && (e.getKeyCode() == KeyEvent.VK_C || e.getKeyCode() == KeyEvent.VK_X)) {
                boolean cut = e.getKeyCode() == KeyEvent.VK_X;
                account.selection(text -> {
                    SwingUtilities.invokeLater(() -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null));
                    if (cut) account.key(true, "Delete", "Delete", 46, "", 0, "");
                });
                return;
            }
            if (command && e.getKeyCode() >= KeyEvent.VK_A && e.getKeyCode() <= KeyEvent.VK_Z) {
                String letter = String.valueOf((char) ('a' + e.getKeyCode() - KeyEvent.VK_A));
                String edit = switch (e.getKeyCode()) {
                    case KeyEvent.VK_A -> "selectAll";
                    case KeyEvent.VK_Z -> e.isShiftDown() ? "redo" : "undo";
                    case KeyEvent.VK_Y -> "redo";
                    default -> "";
                };
                account.key(true, letter, "Key" + letter.toUpperCase(Locale.ROOT), e.getKeyCode(), "", modifiers(e), edit);
                return;
            }
            String[] key = named(e.getKeyCode());
            if (key == null) return;   // a key that types comes as keyTyped
            String text = e.getKeyCode() == KeyEvent.VK_ENTER ? "\r" : "";
            account.key(true, key[0], key[1], Integer.parseInt(key[2]), text, modifiers(e), "");
        }

        private void released(KeyEvent e) {
            String[] key = named(e.getKeyCode());
            if (key != null) account.key(false, key[0], key[1], Integer.parseInt(key[2]), "", modifiers(e), "");
        }

        private void typed(KeyEvent e) {
            char c = e.getKeyChar();
            if (c == KeyEvent.CHAR_UNDEFINED || c < 32 || c == 127 || e.isControlDown() || e.isMetaDown()) return;
            String text = String.valueOf(c);
            int number = Character.isLetterOrDigit(c) ? Character.toUpperCase(c) : 0;
            account.key(true, text, "", number, text, e.isShiftDown() ? 8 : 0, "");
            account.key(false, text, "", number, "", e.isShiftDown() ? 8 : 0, "");
        }

        @Override protected void paintComponent(Graphics g) {
            g.setColor(Theme.CONTENT);
            g.fillRect(0, 0, getWidth(), getHeight());
            BufferedImage img = image;
            if (img != null && account.open() && !account.window) {
                Graphics2D g2 = (Graphics2D) g;
                if (img.getWidth() != getWidth() || img.getHeight() != getHeight())
                    g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.drawImage(img, 0, 0, getWidth(), getHeight(), null);
            } else {
                String text = account.window ? "Opened in a separate window" : account.open() ? "Loading..." : "Browser closed";
                g.setColor(Theme.MUTED);
                g.setFont(Ui.PLAIN);
                g.drawString(text, Math.max(8, (getWidth() - g.getFontMetrics().stringWidth(text)) / 2), getHeight() / 2);
            }
            if (isFocusOwner()) {
                g.setColor(Theme.ACCENT);
                g.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
            }
        }
    }
}
