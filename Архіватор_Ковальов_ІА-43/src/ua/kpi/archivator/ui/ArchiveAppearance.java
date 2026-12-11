package ua.kpi.archivator.ui;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.Icon;
import javax.swing.JFileChooser;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JRootPane;
import javax.swing.KeyStroke;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.UIDefaults;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import javax.swing.border.EmptyBorder;
import javax.swing.border.AbstractBorder;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.plaf.basic.BasicButtonUI;
import javax.swing.plaf.basic.BasicPopupMenuUI;
import javax.swing.plaf.basic.BasicMenuItemUI;
import javax.swing.plaf.basic.BasicSeparatorUI;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.FontUIResource;
import javax.swing.plaf.metal.DefaultMetalTheme;
import javax.swing.plaf.metal.MetalLookAndFeel;
import java.awt.BorderLayout;
import java.awt.BasicStroke;
import java.awt.FlowLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.RenderingHints;
import java.nio.file.Path;

final class ArchiveAppearance {
    static Color BACKGROUND;
    static Color SURFACE;
    static Color TEXT;
    static Color MUTED;
    static Color ACCENT;
    static Color DIVIDER;
    private static Color BUTTON_BACKGROUND;
    static Color BUTTON_HOVER;
    private static Color BUTTON_PRESSED;
    private static Color BUTTON_PRIMARY;
    static Color DROP;
    static Color TABLE_HEADER;
    static Color ROW_ALT;
    static Color SELECTION;
    static final Font FONT = new Font("Segoe UI", Font.PLAIN, 13);

    static { setPalette(true); }

    private final JFrame owner;

    ArchiveAppearance(JFrame owner) {
        this.owner = owner;
    }

    JFileChooser fileChooser(Path directory) {
        return new ArchiveChooser(directory);
    }

    static void stylePopup(JPopupMenu menu) {
        menu.setUI(new BasicPopupMenuUI());
        menu.setOpaque(true);
        menu.setBackground(SURFACE);
        menu.setBorder(new AbstractBorder() {
            @Override public java.awt.Insets getBorderInsets(java.awt.Component component) {
                return new java.awt.Insets(5, 5, 5, 5);
            }
            @Override public java.awt.Insets getBorderInsets(java.awt.Component component, java.awt.Insets insets) {
                insets.set(5, 5, 5, 5);
                return insets;
            }
            @Override public void paintBorder(java.awt.Component component, Graphics graphics, int x, int y, int width, int height) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(DIVIDER);
                g.drawRoundRect(x, y, width - 1, height - 1, 8, 8);
                g.dispose();
            }
        });
        for (java.awt.Component child : menu.getComponents()) if (child instanceof JMenuItem item) {
            item.setOpaque(true);
            item.setBackground(SURFACE);
            item.setForeground(TEXT);
            item.setIconTextGap(12);
            item.setUI(new BasicMenuItemUI() {
                @Override protected void installDefaults() {
                    super.installDefaults();
                    selectionBackground = SELECTION;
                    selectionForeground = TEXT;
                    disabledForeground = MUTED;
                    acceleratorForeground = MUTED;
                    acceleratorSelectionForeground = TEXT;
                }
                @Override protected void paintBackground(Graphics graphics, JMenuItem owner, Color background) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    try {
                        g.setColor(SURFACE);
                        g.fillRect(0, 0, owner.getWidth(), owner.getHeight());
                        if (owner.isArmed()) {
                            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                            g.setColor(SELECTION);
                            g.fillRoundRect(0, 0, owner.getWidth(), owner.getHeight(), 6, 6);
                        }
                    } finally {
                        g.dispose();
                    }
                }
            });
            item.setFont(FONT);
            item.setBorder(new EmptyBorder(5, 12, 5, 16));
        } else if (child instanceof javax.swing.JSeparator separator) {
            separator.setUI(new BasicSeparatorUI() {
                @Override public Dimension getPreferredSize(JComponent component) { return new Dimension(0, 9); }
                @Override public void paint(Graphics graphics, JComponent component) {
                    graphics.setColor(DIVIDER);
                    graphics.drawLine(8, 4, component.getWidth() - 9, 4);
                }
            });
        }
    }

    static void setPalette(boolean dark) {
        if (dark) {
            BACKGROUND = new Color(30, 31, 34);
            SURFACE = new Color(43, 45, 48);
            TEXT = new Color(223, 225, 229);
            MUTED = new Color(157, 160, 168);
            ACCENT = new Color(104, 158, 255);
            DIVIDER = new Color(57, 59, 64);
            BUTTON_BACKGROUND = new Color(47, 49, 54);
            BUTTON_HOVER = new Color(57, 59, 64);
            BUTTON_PRESSED = new Color(67, 69, 75);
            BUTTON_PRIMARY = new Color(53, 116, 240);
            DROP = BACKGROUND;
            TABLE_HEADER = SURFACE;
            ROW_ALT = BACKGROUND;
            SELECTION = new Color(46, 67, 110);
        } else {
            BACKGROUND = Color.WHITE;
            SURFACE = new Color(247, 248, 250);
            TEXT = new Color(39, 40, 46);
            MUTED = new Color(108, 112, 126);
            ACCENT = new Color(49, 108, 219);
            DIVIDER = new Color(223, 225, 229);
            BUTTON_BACKGROUND = Color.WHITE;
            BUTTON_HOVER = new Color(233, 235, 240);
            BUTTON_PRESSED = new Color(220, 224, 232);
            BUTTON_PRIMARY = new Color(49, 108, 219);
            DROP = BACKGROUND;
            TABLE_HEADER = SURFACE;
            ROW_ALT = BACKGROUND;
            SELECTION = new Color(212, 226, 255);
        }
    }

    static void installDialogTheme() {
        MetalLookAndFeel.setCurrentTheme(new DefaultMetalTheme() {
            @Override protected ColorUIResource getPrimary1() { return new ColorUIResource(ACCENT); }
            @Override protected ColorUIResource getPrimary2() { return new ColorUIResource(BUTTON_HOVER); }
            @Override protected ColorUIResource getPrimary3() { return new ColorUIResource(SELECTION); }
            @Override protected ColorUIResource getSecondary1() { return new ColorUIResource(DIVIDER); }
            @Override protected ColorUIResource getSecondary2() { return new ColorUIResource(BUTTON_HOVER); }
            @Override protected ColorUIResource getSecondary3() { return new ColorUIResource(SURFACE); }
            @Override protected ColorUIResource getBlack() { return new ColorUIResource(TEXT); }
            @Override protected ColorUIResource getWhite() { return new ColorUIResource(BACKGROUND); }
            @Override public FontUIResource getControlTextFont() { return new FontUIResource(FONT); }
            @Override public FontUIResource getSystemTextFont() { return getControlTextFont(); }
            @Override public FontUIResource getUserTextFont() { return getControlTextFont(); }

            @Override public void addCustomEntriesToTable(UIDefaults defaults) {
                ColorUIResource background = new ColorUIResource(BACKGROUND);
                ColorUIResource text = new ColorUIResource(TEXT);
                ColorUIResource muted = new ColorUIResource(MUTED);
                defaults.putDefaults(new Object[]{
                        "controlText", text, "textText", text, "textInactiveText", muted,
                        "Button.disabledText", muted, "Label.disabledForeground", muted,
                        "MenuItem.disabledForeground", muted,
                        "TextField.background", background, "TextField.foreground", text,
                        "TextField.caretForeground", text, "TextField.selectionForeground", text,
                        "TextArea.background", background, "TextArea.foreground", text,
                        "List.background", background, "List.foreground", text,
                        "List.selectionForeground", text,
                        "Table.background", background, "Table.foreground", text,
                        "Table.selectionForeground", text, "Viewport.background", background,
                        "FileChooser.openDialogTitleText", "Відкрити",
                        "FileChooser.saveDialogTitleText", "Зберегти",
                        "FileChooser.openButtonText", "Відкрити",
                        "FileChooser.saveButtonText", "Зберегти",
                        "FileChooser.cancelButtonText", "Скасувати",
                        "FileChooser.directoryOpenButtonText", "Відкрити",
                        "FileChooser.openButtonToolTipText", "Відкрити вибране",
                        "FileChooser.saveButtonToolTipText", "Зберегти файл",
                        "FileChooser.cancelButtonToolTipText", "Скасувати вибір",
                        "FileChooser.directoryOpenButtonToolTipText", "Відкрити теку",
                        "FileChooser.lookInLabelText", "Розташування:",
                        "FileChooser.saveInLabelText", "Зберегти в:",
                        "FileChooser.fileNameLabelText", "Ім’я файлу:",
                        "FileChooser.folderNameLabelText", "Ім’я теки:",
                        "FileChooser.filesOfTypeLabelText", "Тип файлів:",
                        "FileChooser.acceptAllFileFilterText", "Усі файли",
                        "FileChooser.upFolderToolTipText", "На рівень вище",
                        "FileChooser.homeFolderToolTipText", "Домашня тека",
                        "FileChooser.newFolderToolTipText", "Нова тека",
                        "FileChooser.listViewButtonToolTipText", "Список",
                        "FileChooser.detailsViewButtonToolTipText", "Таблиця",
                        "FileChooser.viewMenuLabelText", "Вигляд",
                        "FileChooser.listViewActionLabelText", "Список",
                        "FileChooser.detailsViewActionLabelText", "Таблиця",
                        "FileChooser.refreshActionLabelText", "Оновити",
                        "FileChooser.newFolderActionLabelText", "Нова тека",
                        "FileChooser.fileNameHeaderText", "Ім’я",
                        "FileChooser.fileSizeHeaderText", "Розмір",
                        "FileChooser.fileTypeHeaderText", "Тип",
                        "FileChooser.fileDateHeaderText", "Змінено",
                        "FileChooser.fileAttrHeaderText", "Атрибути",
                        "FileChooser.newFolderErrorText", "Не вдалося створити теку.",
                        "FileChooser.newFolderErrorSeparator", " ",
                        "OptionPane.okButtonText", "Гаразд",
                        "OptionPane.cancelButtonText", "Скасувати"
                });
            }
        });
        try {
            UIManager.setLookAndFeel(new MetalLookAndFeel());
            JDialog.setDefaultLookAndFeelDecorated(true);
        } catch (UnsupportedLookAndFeelException e) {
            throw new IllegalStateException(e);
        }
    }

    static JButton styledButton(String title, boolean primary) {
        JButton button = new JButton(title);
        styleButton(button, primary);
        button.setPreferredSize(new Dimension(button.getFontMetrics(button.getFont()).stringWidth(title) + 28, 32));
        return button;
    }

    static Icon entryIcon(boolean folder) {
        return new Icon() {
            public int getIconWidth() { return 19; }
            public int getIconHeight() { return 20; }
            public void paintIcon(java.awt.Component component, Graphics graphics, int x, int y) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.translate(x, y);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setStroke(new BasicStroke(1.2f));
                if (folder) {
                    g.setColor(mix(ACCENT, SURFACE, 0.35f));
                    g.fillRoundRect(1, 4, 8, 6, 2, 2);
                    g.fillRoundRect(1, 7, 17, 11, 2, 2);
                    g.setColor(ACCENT);
                    g.fillRoundRect(1, 9, 17, 9, 2, 2);
                    g.setColor(mix(ACCENT, TEXT, 0.35f));
                    g.drawLine(3, 10, 15, 10);
                } else {
                    java.awt.Polygon page = new java.awt.Polygon(
                            new int[]{4, 11, 16, 16, 4}, new int[]{2, 2, 7, 18, 18}, 5);
                    g.setColor(DROP);
                    g.fillPolygon(page);
                    g.setColor(ACCENT);
                    g.drawPolygon(page);
                    g.drawLine(11, 2, 11, 7);
                    g.drawLine(11, 7, 16, 7);
                    g.setColor(MUTED);
                    g.drawLine(7, 11, 12, 11);
                    g.drawLine(7, 14, 12, 14);
                }
                g.dispose();
            }
        };
    }

    static Icon sortIcon(boolean ascending) {
        return new Icon() {
            public int getIconWidth() { return 8; }
            public int getIconHeight() { return 10; }
            public void paintIcon(java.awt.Component component, Graphics graphics, int x, int y) {
                graphics.setColor(MUTED);
                graphics.fillPolygon(new int[]{x, x + 4, x + 8},
                        ascending ? new int[]{y + 7, y + 3, y + 7} : new int[]{y + 3, y + 7, y + 3}, 3);
            }
        };
    }

    static void styleScrollBar(javax.swing.JScrollBar bar) {
        boolean vertical = bar.getOrientation() == javax.swing.JScrollBar.VERTICAL;
        bar.setPreferredSize(vertical ? new Dimension(12, 0) : new Dimension(0, 12));
        bar.setUnitIncrement(24);
        bar.setUI(new BasicScrollBarUI() {
            @Override protected JButton createDecreaseButton(int orientation) { return blankButton(); }
            @Override protected JButton createIncreaseButton(int orientation) { return blankButton(); }
            private JButton blankButton() {
                JButton button = new JButton();
                button.setPreferredSize(new Dimension(0, 0));
                button.setMinimumSize(new Dimension(0, 0));
                button.setMaximumSize(new Dimension(0, 0));
                return button;
            }
            @Override protected void paintTrack(Graphics graphics, JComponent component, java.awt.Rectangle bounds) {
                graphics.setColor(SURFACE);
                graphics.fillRect(bounds.x, bounds.y, bounds.width, bounds.height);
            }
            @Override protected void paintThumb(Graphics graphics, JComponent component, java.awt.Rectangle bounds) {
                if (!bar.isEnabled() || bounds.isEmpty()) return;
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(isThumbRollover() || isDragging ? MUTED : mix(DIVIDER, MUTED, 0.25f));
                g.fillRoundRect(bounds.x + 3, bounds.y + 3, Math.max(4, bounds.width - 6),
                        Math.max(4, bounds.height - 6), 6, 6);
                g.dispose();
            }
        });
    }

    static void setActionIcon(JButton button, String kind) {
        button.setIcon(new Icon() {
            public int getIconWidth() { return 18; }
            public int getIconHeight() { return 20; }
            public void paintIcon(java.awt.Component component, Graphics graphics, int x, int y) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.translate(x, y);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(component.isEnabled() && component instanceof JComponent owner
                        && Boolean.TRUE.equals(owner.getClientProperty("primary")) ? Color.WHITE : MUTED);
                switch (kind) {
                    case "new" -> {
                        g.drawRect(3, 2, 10, 15);
                        g.drawLine(10, 12, 17, 12);
                        g.drawLine(14, 9, 14, 16);
                    }
                    case "open" -> {
                        g.drawPolyline(new int[]{1, 1, 7, 9, 16, 16}, new int[]{15, 4, 4, 7, 7, 10}, 6);
                        g.drawPolygon(new int[]{1, 4, 17, 14}, new int[]{16, 10, 10, 16}, 4);
                    }
                    case "add" -> {
                        g.drawRoundRect(1, 3, 15, 14, 2, 2);
                        g.drawLine(5, 10, 12, 10);
                        g.drawLine(9, 6, 9, 14);
                    }
                    case "extract" -> {
                        g.drawLine(9, 2, 9, 12);
                        g.drawLine(5, 8, 9, 12);
                        g.drawLine(13, 8, 9, 12);
                        g.drawPolyline(new int[]{2, 2, 16, 16}, new int[]{13, 17, 17, 13}, 4);
                    }
                    case "test" -> {
                        g.drawOval(1, 2, 15, 15);
                        g.drawPolyline(new int[]{5, 8, 13}, new int[]{10, 13, 7}, 3);
                    }
                    case "delete" -> {
                        g.drawLine(2, 5, 16, 5);
                        g.drawLine(6, 2, 12, 2);
                        g.drawRect(4, 5, 10, 12);
                        g.drawLine(8, 8, 8, 14);
                        g.drawLine(11, 8, 11, 14);
                    }
                    case "date" -> {
                        g.drawRoundRect(1, 4, 15, 13, 2, 2);
                        g.drawLine(1, 8, 16, 8);
                        g.drawLine(5, 2, 5, 6);
                        g.drawLine(12, 2, 12, 6);
                        g.drawLine(5, 12, 6, 12);
                        g.drawLine(11, 12, 12, 12);
                    }
                    default -> throw new IllegalArgumentException(kind);
                }
                g.dispose();
            }
        });
        Dimension size = button.getPreferredSize();
        button.setPreferredSize(new Dimension(size.width + 25, size.height));
    }

    private static void styleButton(JButton button, boolean primary) {
        button.setUI(new BasicButtonUI() {
            @Override public void paint(Graphics graphics, JComponent component) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                boolean enabled = button.isEnabled();
                boolean pressed = enabled && button.getModel().isArmed() && button.getModel().isPressed();
                boolean quiet = Boolean.TRUE.equals(button.getClientProperty("quiet"));
                boolean hover = enabled && button.getModel().isRollover();
                Color fill = !enabled ? SURFACE : primary ? BUTTON_PRIMARY
                        : pressed ? BUTTON_PRESSED : hover ? BUTTON_HOVER : BUTTON_BACKGROUND;
                if (primary && enabled && (hover || pressed))
                    fill = mix(fill, pressed ? Color.BLACK : Color.WHITE, pressed ? 0.16f : 0.08f);
                int width = button.getWidth();
                int height = button.getHeight();
                if (!quiet || hover || pressed) {
                    g.setColor(fill);
                    g.fillRoundRect(1, 1, width - 2, height - 2, 6, 6);
                    if (!quiet && !primary) {
                        g.setColor(DIVIDER);
                        g.drawRoundRect(1, 1, width - 3, height - 3, 6, 6);
                    }
                }
                g.setFont(button.getFont());
                g.setColor(!enabled ? MUTED : primary ? Color.WHITE : TEXT);
                FontMetrics metrics = g.getFontMetrics();
                boolean dropdown = Boolean.TRUE.equals(button.getClientProperty("dropdown"));
                int textWidth = metrics.stringWidth(button.getText());
                Icon icon = button.getIcon();
                int iconWidth = icon == null ? 0 : icon.getIconWidth() + 7;
                int groupX = (width - textWidth - iconWidth - (dropdown ? 14 : 0)) / 2;
                if (icon != null) icon.paintIcon(button, g, groupX, (height - icon.getIconHeight()) / 2);
                int textX = groupX + iconWidth;
                g.drawString(button.getText(), textX, (height - metrics.getHeight()) / 2 + metrics.getAscent());
                if (dropdown) {
                    int x = textX + textWidth + 7;
                    int y = height / 2 - 1;
                    g.setStroke(new BasicStroke(1.3f));
                    g.drawLine(x, y, x + 3, y + 3);
                    g.drawLine(x + 3, y + 3, x + 6, y);
                }
                if (button.isFocusOwner()) {
                    g.setColor(ACCENT);
                    g.drawRoundRect(2, 2, width - 5, height - 5, 5, 5);
                }
                g.dispose();
            }
        });
        button.putClientProperty("primary", primary);
        button.setFont(FONT);
        button.setOpaque(false);
        button.setBorder(new EmptyBorder(7, 12, 7, 12));
        button.setContentAreaFilled(false);
        button.setBorderPainted(false);
        button.setFocusPainted(false);
        button.setRolloverEnabled(true);
        button.setCursor(new java.awt.Cursor(java.awt.Cursor.HAND_CURSOR));
    }

    private static Color mix(Color first, Color second, float amount) {
        return new Color(Math.round(first.getRed() * (1 - amount) + second.getRed() * amount),
                Math.round(first.getGreen() * (1 - amount) + second.getGreen() * amount),
                Math.round(first.getBlue() * (1 - amount) + second.getBlue() * amount));
    }

    private static void styleChooser(Container container, JButton approveButton) {
        for (Component component : container.getComponents()) {
            if (component instanceof JButton button && button.getText() != null && !button.getText().isBlank()) {
                boolean approve = button == approveButton;
                styleButton(button, approve);
                if (approve) container.setComponentZOrder(button, container.getComponentCount() - 1);
            } else if (component instanceof JScrollPane pane) {
                styleScrollBar(pane.getVerticalScrollBar());
                styleScrollBar(pane.getHorizontalScrollBar());
            } else if (component instanceof Container nested) {
                styleChooser(nested, approveButton);
            }
        }
    }

    private static JComponent resizeGrip(JDialog dialog) {
        JComponent grip = new JComponent() {
            @Override protected void paintComponent(Graphics graphics) {
                graphics.setColor(MUTED);
                graphics.drawLine(3, 10, 11, 2);
                graphics.drawLine(7, 10, 11, 6);
            }
        };
        grip.setPreferredSize(new Dimension(15, 14));
        grip.setCursor(Cursor.getPredefinedCursor(Cursor.SE_RESIZE_CURSOR));
        MouseAdapter resize = new MouseAdapter() {
            private Point origin;
            private Dimension size;
            @Override public void mousePressed(MouseEvent e) {
                origin = e.getLocationOnScreen();
                size = dialog.getSize();
            }
            @Override public void mouseDragged(MouseEvent e) {
                Dimension minimum = dialog.getMinimumSize();
                dialog.setSize(Math.max(minimum.width, size.width + e.getXOnScreen() - origin.x),
                        Math.max(minimum.height, size.height + e.getYOnScreen() - origin.y));
            }
        };
        grip.addMouseListener(resize);
        grip.addMouseMotionListener(resize);
        return grip;
    }

    private final class ArchiveChooser extends JFileChooser {
        private ArchiveChooser(Path directory) {
            super(directory == null ? null : directory.toFile());
        }

        @Override protected JDialog createDialog(Component parent) {
            String title = getUI().getDialogTitle(this);
            JButton approveButton = getUI().getDefaultButton(this);
            styleChooser(this, approveButton);
            getAccessibleContext().setAccessibleDescription(title);
            JDialog dialog = themedDialog(title, this);
            dialog.setComponentOrientation(getComponentOrientation());
            dialog.getRootPane().setDefaultButton(approveButton);
            dialog.setResizable(true);
            dialog.setMinimumSize(new Dimension(620, 420));
            JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
            footer.setBackground(SURFACE);
            footer.add(resizeGrip(dialog));
            dialog.getContentPane().add(footer, BorderLayout.SOUTH);
            dialog.pack();
            dialog.setLocationRelativeTo(parent);
            return dialog;
        }
    }

    JDialog themedDialog(String title, JComponent body) {
        JDialog dialog = new JDialog(owner, title, true);
        dialog.setUndecorated(true);
        dialog.getRootPane().setWindowDecorationStyle(JRootPane.NONE);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.setResizable(false);
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createLineBorder(DIVIDER));

        JPanel heading = new JPanel(new BorderLayout());
        heading.setBackground(SURFACE);
        heading.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, DIVIDER), new EmptyBorder(5, 16, 5, 7)));
        JLabel caption = new JLabel(title);
        caption.setFont(FONT.deriveFont(Font.BOLD, 14f));
        caption.setForeground(TEXT);
        heading.add(caption, BorderLayout.CENTER);
        JButton close = styledButton("×", false);
        close.setFont(FONT.deriveFont(19f));
        close.putClientProperty("quiet", true);
        close.setPreferredSize(new Dimension(28, 28));
        close.setToolTipText("Закрити");
        close.getAccessibleContext().setAccessibleName("Закрити");
        close.addActionListener(e -> dialog.dispatchEvent(new WindowEvent(dialog, WindowEvent.WINDOW_CLOSING)));
        heading.add(close, BorderLayout.EAST);
        MouseAdapter drag = new MouseAdapter() {
            private Point offset;
            @Override public void mousePressed(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e)) {
                    Point location = dialog.getLocationOnScreen();
                    offset = new Point(e.getXOnScreen() - location.x, e.getYOnScreen() - location.y);
                }
            }
            @Override public void mouseDragged(MouseEvent e) {
                if (offset != null) dialog.setLocation(e.getXOnScreen() - offset.x, e.getYOnScreen() - offset.y);
            }
            @Override public void mouseReleased(MouseEvent e) { offset = null; }
        };
        caption.addMouseListener(drag);
        caption.addMouseMotionListener(drag);
        panel.add(heading, BorderLayout.NORTH);
        panel.add(body, BorderLayout.CENTER);
        dialog.setContentPane(panel);
        dialog.getRootPane().registerKeyboardAction(
                e -> dialog.dispatchEvent(new WindowEvent(dialog, WindowEvent.WINDOW_CLOSING)),
                KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        return dialog;
    }

    private JScrollPane messagePane(String message, Font font, int maxRows) {
        JTextArea text = new JTextArea(message, 0, 54);
        text.setEditable(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setFont(font);
        text.setCaretPosition(0);
        text.setBorder(new EmptyBorder(8, 9, 8, 9));
        JScrollPane pane = new JScrollPane(text);
        pane.setBorder(BorderFactory.createLineBorder(DIVIDER));
        int height = Math.min(text.getPreferredSize().height,
                maxRows * text.getFontMetrics(font).getHeight() + 16);
        pane.setPreferredSize(new Dimension(550, height + 2));
        styleScrollBar(pane.getVerticalScrollBar());
        return pane;
    }

    int showOptions(String title, JComponent body, JTextField focus, String... options) {
        JPanel panel = new JPanel(new BorderLayout(0, 16));
        panel.setBackground(BACKGROUND);
        panel.setBorder(new EmptyBorder(16, 18, 14, 18));
        panel.add(body, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        actions.setOpaque(false);
        panel.add(actions, BorderLayout.SOUTH);
        JDialog dialog = themedDialog(title, panel);
        int[] result = {-1};
        for (int i = options.length - 1; i >= 0; i--) {
            int choice = i;
            JButton button = styledButton(options[i], i == 0);
            button.addActionListener(e -> {
                result[0] = choice;
                dialog.dispose();
            });
            actions.add(button);
            if (i == 0) dialog.getRootPane().setDefaultButton(button);
        }
        if (focus != null) dialog.addWindowListener(new WindowAdapter() {
            @Override public void windowOpened(WindowEvent e) {
                focus.requestFocusInWindow();
                focus.selectAll();
            }
        });
        dialog.setMinimumSize(new Dimension(420, 0));
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return result[0];
    }

    String promptText(String title, String label, String hint, String initial, String approve) {
        JTextField input = new JTextField(initial, 32);
        JPanel field = dialogField(label, input);
        if (hint != null) {
            JLabel help = new JLabel(hint);
            help.setFont(FONT.deriveFont(12f));
            help.setForeground(MUTED);
            help.setBorder(new EmptyBorder(6, 0, 0, 0));
            field.add(help, BorderLayout.SOUTH);
        }
        return showOptions(title, field, input, approve, "Скасувати") == 0 ? input.getText() : null;
    }

    JPanel dialogField(String label, JTextField input) {
        JPanel field = new JPanel(new BorderLayout(0, 7));
        field.setOpaque(false);
        JLabel caption = new JLabel(label);
        caption.setLabelFor(input);
        field.add(caption, BorderLayout.NORTH);
        input.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(DIVIDER), new EmptyBorder(7, 9, 7, 9)));
        field.add(input, BorderLayout.CENTER);
        return field;
    }

    void showResult(String result) {
        showOptions("Результат", messagePane(result, new Font(Font.MONOSPACED, Font.PLAIN, 13), 6),
                null, "Готово");
    }

    void error(String message) {
        showOptions("Помилка", messagePane(message, FONT, 8), null, "Гаразд");
    }
}
