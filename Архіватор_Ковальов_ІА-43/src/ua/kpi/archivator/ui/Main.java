package ua.kpi.archivator.ui;

import ua.kpi.archivator.archive.ArchiveItem;
import ua.kpi.archivator.archive.ArchiveService;
import ua.kpi.archivator.codec.ArchiveCodec;
import ua.kpi.archivator.network.PeerDiscovery;
import ua.kpi.archivator.network.PeerTransfer;

import javax.swing.AbstractButton;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.Icon;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JProgressBar;
import javax.swing.KeyStroke;
import javax.swing.RowFilter;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.TransferHandler;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicProgressBarUI;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.BorderLayout;
import java.awt.BasicStroke;
import java.awt.FlowLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.datatransfer.DataFlavor;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Callable;

import static ua.kpi.archivator.ui.ArchiveAppearance.ACCENT;
import static ua.kpi.archivator.ui.ArchiveAppearance.BACKGROUND;
import static ua.kpi.archivator.ui.ArchiveAppearance.BUTTON_HOVER;
import static ua.kpi.archivator.ui.ArchiveAppearance.DIVIDER;
import static ua.kpi.archivator.ui.ArchiveAppearance.DROP;
import static ua.kpi.archivator.ui.ArchiveAppearance.FONT;
import static ua.kpi.archivator.ui.ArchiveAppearance.MUTED;
import static ua.kpi.archivator.ui.ArchiveAppearance.ROW_ALT;
import static ua.kpi.archivator.ui.ArchiveAppearance.SELECTION;
import static ua.kpi.archivator.ui.ArchiveAppearance.SURFACE;
import static ua.kpi.archivator.ui.ArchiveAppearance.TABLE_HEADER;
import static ua.kpi.archivator.ui.ArchiveAppearance.TEXT;
import static ua.kpi.archivator.ui.ArchiveAppearance.entryIcon;
import static ua.kpi.archivator.ui.ArchiveAppearance.installDialogTheme;
import static ua.kpi.archivator.ui.ArchiveAppearance.setActionIcon;
import static ua.kpi.archivator.ui.ArchiveAppearance.setPalette;
import static ua.kpi.archivator.ui.ArchiveAppearance.sortIcon;
import static ua.kpi.archivator.ui.ArchiveAppearance.stylePopup;
import static ua.kpi.archivator.ui.ArchiveAppearance.styleScrollBar;
import static ua.kpi.archivator.ui.ArchiveAppearance.styledButton;

public final class Main extends JFrame {
    enum ArchiveFormat {
        ZIP("ZIP", ".zip", "zip"), TAR_GZ("TAR.GZ", ".tar.gz", "gz"),
        RAR("RAR", ".rar", "rar"), ACE("ACE", ".ace", "ace");
        final String label;
        final String suffix;
        final FileNameExtensionFilter filter;
        ArchiveFormat(String label, String suffix, String filterExtension) {
            this.label = label;
            this.suffix = suffix;
            this.filter = new FileNameExtensionFilter(label + " (*" + suffix + ")", filterExtension);
        }
        static ArchiveFormat from(Path path) {
            String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
            for (ArchiveFormat format : values()) if (name.endsWith(format.suffix)) return format;
            return null;
        }
        Path withExtension(Path path) {
            String name = path.getFileName().toString();
            if (name.toLowerCase(Locale.ROOT).endsWith(suffix)) return path;
            ArchiveFormat previous = from(path);
            if (previous != null) name = name.substring(0, name.length() - previous.suffix.length());
            return path.resolveSibling(name + suffix);
        }

        String limits() {
            return switch (this) {
                case ZIP -> "Для великих файлів застосовується ZIP64. Методи: Store і DEFLATE.";
                case TAR_GZ -> "Для великих файлів використовуються заголовки PAX.";
                case RAR -> "Словник читання RAR — до 256 МіБ. Це пам’ять декодера.";
                case ACE -> "Запис ACE 1.x: до 4 ГіБ мінус 1 байт на один файл.";
            };
        }
    }
    private static final Icon FOLDER_ICON = entryIcon(true);
    private static final Icon FILE_ICON = entryIcon(false);
    private final ArchiveAppearance appearance = new ArchiveAppearance(this);
    private final ArchiveService service = new ArchiveService();
    private final DefaultTableModel model = new DefaultTableModel(new String[]{"Назва / шлях", "Тип", "Розмір", "Змінено"}, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
        @Override public Class<?> getColumnClass(int column) { return column == 2 ? Long.class : String.class; }
    };
    private final JTable table = new JTable(model);
    private final TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(model);
    private final JLabel status = new JLabel("Перетягніть файл для створення ZIP або відкрийте готовий архів.");
    private final JLabel currentArchive = new JLabel("Архів не відкрито");
    private final JLabel archivePath = new JLabel("Створіть новий архів або відкрийте наявний");
    private final JPanel content = new JPanel(new CardLayout());
    private final JLabel emptyTitle = new JLabel("Архів не відкрито");
    private final JLabel emptyHint = new JLabel("Перетягніть файл чи теку для створення ZIP або архів для відкриття.");
    private final JLabel listHint = new JLabel("Перетягніть файли або теки сюди, щоб додати їх до архіву.");
    private final JLabel countLabel = new JLabel("0 елементів");
    private final JTextField search = new JTextField(20);
    private final List<ArchiveItem> rows = new ArrayList<>();
    private final List<AbstractButton> buttons = new ArrayList<>();
    private final List<JButton> chromeButtons = new ArrayList<>();
    private final DateTimeFormatter dateFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withResolverStyle(java.time.format.ResolverStyle.STRICT).withZone(ZoneId.systemDefault());
    private final JPopupMenu compressionMenu = new JPopupMenu();
    private final JPopupMenu formatMenu = new JPopupMenu();
    private final JPopupMenu toolsMenu = new JPopupMenu();
    private final JPopupMenu fileMenu = new JPopupMenu();
    private final JPopupMenu contextMenu = new JPopupMenu();
    private JPanel root;
    private JPanel titleBar;
    private JPanel menuBar;
    private JPanel actionBar;
    private JPanel addressBar;
    private JPanel listView;
    private JPanel empty;
    private JPanel dropZone;
    private JScrollPane scrollPane;
    private JPanel tableCorner;
    private JLabel dropIcon;
    private JLabel listTitle;
    private JLabel searchLabel;
    private JLabel titleLabel;
    private JLabel folderLocation;
    private JLabel selectionSummary;
    private JTextField archiveLocation;
    private JPanel footerPanel;
    private JProgressBar operationProgress;
    private JButton cancelTransferButton;
    private JButton copyAddressButton;
    private List<PeerDiscovery.Endpoint> receivingAddresses;
    private PeerTransfer.Options peerOptions = PeerTransfer.DEFAULT;
    private PeerTransfer.Control activeTransfer;
    private JButton folderUpButton;
    private JButton folderRootButton;
    private JButton testActionButton;
    private JButton archiveCloseButton;
    private Path currentFolder = Path.of("");
    private String archiveStatistics = "";
    private JButton themeButton;
    private JButton maximizeButton;
    private boolean darkMode = true;
    private JButton compressionButton;
    private JButton formatButton;
    private ArchiveFormat selectedArchiveFormat = ArchiveFormat.ZIP;
    private ArchiveCodec.CompressionStrategy selectedCompression = ArchiveCodec.CompressionStrategy.NORMAL;
    private JButton removeButton;
    private JButton dateButton;
    private JButton extractButton;
    private JMenuItem testButton;
    private JMenuItem checksumButton;
    private JMenuItem splitButton;
    private JMenuItem copyZipButton;
    private JMenuItem localPeerButton;
    private JMenuItem closeArchiveButton;
    private JMenuItem contextEnter;
    private JMenuItem contextUnpack;
    private JMenuItem contextVerify;
    private JMenuItem contextDate;
    private JMenuItem contextRename;
    private JMenuItem contextRemove;
    private Path shownArchive;
    private boolean busy;

    private Main() {
        super("Архіватор");
        setUndecorated(true);
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(1260, 740);
        setMinimumSize(new Dimension(1180, 560));
        setLocationRelativeTo(null);
        setContentPane(createView());
        addWindowStateListener(event -> {
            boolean maximized = (event.getNewState() & JFrame.MAXIMIZED_BOTH) == JFrame.MAXIMIZED_BOTH;
            maximizeButton.putClientProperty("maximized", maximized);
            maximizeButton.setToolTipText(maximized ? "Відновити розмір" : "Розгорнути");
            maximizeButton.getAccessibleContext().setAccessibleName(maximizeButton.getToolTipText());
            maximizeButton.repaint();
        });
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) {
                try { service.close(); } catch (IOException ignored) { }
            }
        });
    }

    private JPanel createView() {
        root = new JPanel(new BorderLayout());
        root.setBackground(BACKGROUND);

        JPanel top = new JPanel(new BorderLayout());
        top.setBackground(SURFACE);
        menuBar = new JPanel(new BorderLayout());
        menuBar.setBackground(SURFACE);
        menuBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, DIVIDER));
        JPanel menuItems = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
        menuItems.setBorder(new EmptyBorder(0, 12, 0, 0));
        menuItems.setBackground(SURFACE);
        addTool(fileMenu, "Новий архів", this::createArchive);
        addTool(fileMenu, "Відкрити архів", this::openArchive);
        closeArchiveButton = addTool(fileMenu, "Закрити архів", this::closeArchive);
        JButton fileButton = styledButton("Файл", false);
        fileButton.setPreferredSize(new Dimension(78, 30));
        fileButton.putClientProperty("quiet", true);
        fileButton.putClientProperty("dropdown", true);
        fileButton.addActionListener(e -> fileMenu.show(fileButton, 0, fileButton.getHeight()));
        menuItems.add(fileButton);
        buttons.add(fileButton);
        menuBar.add(menuItems, BorderLayout.WEST);
        themeButton = styledButton("Світла тема", false);
        themeButton.putClientProperty("quiet", true);
        themeButton.setPreferredSize(new Dimension(themeButton.getFontMetrics(themeButton.getFont())
                .stringWidth("Світла тема") + 28, 30));
        themeButton.setToolTipText("Перемкнути світлу або темну тему");
        themeButton.addActionListener(e -> {
            darkMode = !darkMode;
            applyTheme();
        });
        JPanel themeArea = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 2));
        themeArea.setBackground(SURFACE);
        themeArea.add(themeButton);
        menuBar.add(themeArea, BorderLayout.EAST);

        actionBar = new JPanel(new BorderLayout(10, 0));
        actionBar.setBackground(SURFACE);
        JPanel mainActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0));
        mainActions.setBackground(SURFACE);
        setActionIcon(addButton(mainActions, "Новий", "Створити архів · Ctrl+N", this::createArchive, false), "new");
        setActionIcon(addButton(mainActions, "Відкрити", "Відкрити архів · Ctrl+O", this::openArchive, false), "open");
        JButton addButton = addButton(mainActions, "Додати", "Вибрати файли й теки · Insert", this::addFiles, true);
        extractButton = addButton(mainActions, "Розпакувати", "Розпакувати весь архів · Ctrl+E", this::extract, false);
        testActionButton = addButton(mainActions, "Перевірити", "Перевірити архів · Ctrl+T", this::test, false);
        removeButton = addButton(mainActions, "Видалити", "Видалити вибрані елементи · Delete", this::removeFiles, false);
        dateButton = addButton(mainActions, "Дата", "Змінити дату й час вибраного елемента", this::editDate, false);
        setActionIcon(addButton, "add");
        setActionIcon(extractButton, "extract");
        setActionIcon(testActionButton, "test");
        setActionIcon(removeButton, "delete");
        setActionIcon(dateButton, "date");
        dateButton.setText("");
        dateButton.setPreferredSize(new Dimension(32, 32));
        dateButton.getAccessibleContext().setAccessibleName("Змінити дату й час");
        for (java.awt.Component child : mainActions.getComponents())
            if (child instanceof JButton button && button != addButton) button.putClientProperty("quiet", true);
        actionBar.add(mainActions, BorderLayout.WEST);

        JPanel options = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        options.setBackground(SURFACE);
        formatButton = styledButton("Формат: " + selectedArchiveFormat.label, false);
        formatButton.putClientProperty("dropdown", true);
        formatButton.setToolTipText("Формат нового архіву для кнопки «Новий» та перетягування у порожнє вікно");
        int formatWidth = 0;
        for (ArchiveFormat format : ArchiveFormat.values()) {
            formatWidth = Math.max(formatWidth, formatButton.getFontMetrics(formatButton.getFont())
                    .stringWidth("Формат: " + format.label) + 42);
            addTool(formatMenu, format.label, () -> selectArchiveFormat(format));
        }
        formatButton.setPreferredSize(new Dimension(formatWidth, 32));
        formatButton.addActionListener(e -> formatMenu.show(formatButton, 0, formatButton.getHeight() + 3));
        options.add(formatButton);
        buttons.add(formatButton);
        compressionButton = styledButton("Стиснення: Звичайний", false);
        compressionButton.putClientProperty("dropdown", true);
        compressionButton.setToolTipText("Рівень стиснення під час додавання файлів");
        int compressionWidth = 0;
        for (ArchiveCodec.CompressionStrategy strategy : ArchiveCodec.CompressionStrategy.values()) {
            compressionWidth = Math.max(compressionWidth, compressionButton.getFontMetrics(compressionButton.getFont())
                    .stringWidth("Стиснення: " + strategy) + 42);
            JMenuItem item = new JMenuItem(strategy.toString());
            item.setFont(FONT);
            item.setBorder(new EmptyBorder(5, 12, 5, 16));
            item.addActionListener(e -> {
                service.setCompression(strategy);
                selectedCompression = strategy;
                compressionButton.setText("Стиснення: " + strategy);
                compressionButton.repaint();
            });
            compressionMenu.add(item);
        }
        compressionButton.setPreferredSize(new Dimension(compressionWidth, 32));
        compressionButton.addActionListener(e -> compressionMenu.show(compressionButton, 0, compressionButton.getHeight() + 3));
        options.add(compressionButton);
        buttons.add(compressionButton);
        testButton = addTool(toolsMenu, "Перевірити архів", this::test);
        checksumButton = addTool(toolsMenu, "Обчислити / звірити SHA-256…", this::checksum);
        splitButton = addTool(toolsMenu, "Поділити на частини…", this::split);
        addTool(toolsMenu, "Зібрати з частин…", this::join);
        copyZipButton = addTool(toolsMenu, "Зберегти копію як ZIP…", this::saveAsZip);
        toolsMenu.addSeparator();
        addTool(toolsMenu, "Надіслати / прийняти…", this::peerDialog);
        localPeerButton = addTool(toolsMenu, "Передати на цьому ПК…", this::localPeerTransfer);
        addTool(toolsMenu, "Параметри передавання…", this::configurePeer);
        addTool(toolsMenu, "Межі форматів…", this::showFormatLimits);
        JButton toolsButton = styledButton("Інструменти", false);
        toolsButton.setPreferredSize(new Dimension(toolsButton.getPreferredSize().width + 10, 30));
        toolsButton.putClientProperty("quiet", true);
        toolsButton.putClientProperty("dropdown", true);
        toolsButton.setToolTipText("Перевірка, частини та передавання");
        toolsButton.addActionListener(e -> toolsMenu.show(toolsButton, 0, toolsButton.getHeight() + 2));
        menuItems.add(toolsButton);
        buttons.add(toolsButton);
        actionBar.add(options, BorderLayout.EAST);
        top.add(actionBar, BorderLayout.CENTER);
        addressBar = new JPanel(new BorderLayout(14, 0));
        addressBar.setBackground(SURFACE);
        JLabel addressLabel = new JLabel("Архів:");
        addressLabel.setFont(FONT.deriveFont(13f));
        addressLabel.setForeground(MUTED);
        JPanel archiveDetails = new JPanel();
        archiveDetails.setLayout(new BoxLayout(archiveDetails, BoxLayout.Y_AXIS));
        currentArchive.setFont(FONT.deriveFont(Font.BOLD, 14f));
        currentArchive.setForeground(TEXT);
        currentArchive.setAlignmentX(LEFT_ALIGNMENT);
        archiveDetails.add(currentArchive);
        archiveLocation = new JTextField();
        archiveLocation.setEditable(false);
        archiveLocation.setFont(FONT.deriveFont(12f));
        archiveLocation.setBorder(null);
        archiveLocation.setOpaque(false);
        archiveLocation.setAlignmentX(LEFT_ALIGNMENT);
        archiveDetails.add(archiveLocation);
        addressBar.add(archiveDetails, BorderLayout.CENTER);
        archivePath.setFont(FONT.deriveFont(12f));
        archivePath.setForeground(MUTED);
        archiveCloseButton = styledButton("Закрити", false);
        archiveCloseButton.setPreferredSize(new Dimension(90, 30));
        archiveCloseButton.setToolTipText("Закрити поточний архів · Ctrl+W");
        archiveCloseButton.addActionListener(event -> closeArchive());
        addressBar.add(archiveCloseButton, BorderLayout.EAST);
        buttons.add(archiveCloseButton);
        top.add(addressBar, BorderLayout.SOUTH);
        JPanel chrome = new JPanel(new BorderLayout());
        chrome.setBackground(SURFACE);
        chrome.add(createTitleBar(), BorderLayout.NORTH);
        chrome.add(top, BorderLayout.CENTER);
        root.add(chrome, BorderLayout.NORTH);
        styleTable();
        table.setRowSorter(sorter);
        sorter.setSortKeys(List.of(new javax.swing.RowSorter.SortKey(0, javax.swing.SortOrder.ASCENDING)));
        table.getSelectionModel().addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) updateControls(); });
        listView = new JPanel(new BorderLayout());
        listView.setBackground(SURFACE);
        JPanel listHeader = new JPanel(new BorderLayout());
        listHeader.setBackground(SURFACE);
        listHeader.setBorder(new EmptyBorder(8, 12, 8, 12));
        JPanel listLabels = new JPanel();
        listLabels.setBackground(SURFACE);
        listLabels.setLayout(new BoxLayout(listLabels, BoxLayout.Y_AXIS));
        listTitle = new JLabel("Вміст архіву");
        listTitle.setFont(FONT.deriveFont(13f));
        listTitle.setForeground(TEXT);
        listTitle.setAlignmentX(LEFT_ALIGNMENT);
        listHint.setFont(FONT.deriveFont(12f));
        listHint.setForeground(MUTED);
        listHint.setAlignmentX(LEFT_ALIGNMENT);
        listHint.setVisible(false);
        listLabels.add(listTitle);
        listLabels.add(Box.createVerticalStrut(3));
        listLabels.add(listHint);
        listHeader.add(listLabels, BorderLayout.WEST);
        JPanel searchArea = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        searchArea.setBackground(SURFACE);
        countLabel.setFont(FONT.deriveFont(13f));
        countLabel.setForeground(MUTED);
        searchArea.add(countLabel);
        searchLabel = new JLabel("Пошук");
        searchLabel.setFont(FONT.deriveFont(13f));
        searchLabel.setForeground(MUTED);
        searchArea.add(searchLabel);
        search.setFont(FONT);
        search.setPreferredSize(new Dimension(220, 28));
        search.setColumns(16);
        search.setToolTipText("Пошук файлів і тек у цьому архіві");
        searchArea.add(search);
        search.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { filterRows(); }
            public void removeUpdate(DocumentEvent e) { filterRows(); }
            public void changedUpdate(DocumentEvent e) { filterRows(); }
        });
        listHeader.add(searchArea, BorderLayout.EAST);
        JPanel navigation = new JPanel(new BorderLayout(10, 0));
        navigation.setBorder(new EmptyBorder(4, 0, 0, 0));
        JPanel navigationButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        folderRootButton = styledButton("Корінь", false);
        folderRootButton.setPreferredSize(new Dimension(72, 28));
        folderRootButton.putClientProperty("quiet", true);
        folderRootButton.setToolTipText("Повернутися до кореня архіву · Alt+Home");
        folderRootButton.addActionListener(event -> navigateTo(Path.of("")));
        folderUpButton = styledButton("Вгору", false);
        folderUpButton.setPreferredSize(new Dimension(70, 28));
        folderUpButton.putClientProperty("quiet", true);
        folderUpButton.setToolTipText("На рівень вище · Backspace");
        folderUpButton.addActionListener(event -> navigateUp());
        navigationButtons.add(folderRootButton);
        navigationButtons.add(folderUpButton);
        folderLocation = new JLabel("/");
        folderLocation.setFont(FONT.deriveFont(13f));
        navigation.add(navigationButtons, BorderLayout.WEST);
        navigation.add(folderLocation, BorderLayout.CENTER);
        listHeader.add(navigation, BorderLayout.SOUTH);
        buttons.add(folderRootButton);
        buttons.add(folderUpButton);
        listView.add(listHeader, BorderLayout.NORTH);
        scrollPane = new JScrollPane(table);
        scrollPane.setColumnHeaderView(table.getTableHeader());
        scrollPane.setBorder(null);
        styleScrollBar(scrollPane.getVerticalScrollBar());
        styleScrollBar(scrollPane.getHorizontalScrollBar());
        tableCorner = new JPanel();
        scrollPane.setCorner(JScrollPane.UPPER_RIGHT_CORNER, tableCorner);
        scrollPane.getViewport().setBackground(SURFACE);
        listView.add(scrollPane, BorderLayout.CENTER);
        content.add(listView, "table");
        empty = new JPanel(new GridBagLayout());
        empty.setBackground(BACKGROUND);
        dropZone = new JPanel(new GridBagLayout());
        dropZone.setBackground(DROP);
        JPanel message = new JPanel();
        message.setOpaque(false);
        message.setLayout(new BoxLayout(message, BoxLayout.Y_AXIS));
        dropIcon = new JLabel("↓");
        dropIcon.setFont(FONT.deriveFont(Font.BOLD, 30f));
        dropIcon.setForeground(ACCENT);
        dropIcon.setAlignmentX(CENTER_ALIGNMENT);
        emptyTitle.setFont(FONT.deriveFont(Font.BOLD, 19f));
        emptyTitle.setForeground(TEXT);
        emptyHint.setFont(FONT);
        emptyHint.setForeground(MUTED);
        emptyTitle.setAlignmentX(CENTER_ALIGNMENT);
        emptyHint.setAlignmentX(CENTER_ALIGNMENT);
        message.add(dropIcon);
        message.add(Box.createVerticalStrut(9));
        message.add(emptyTitle);
        message.add(Box.createVerticalStrut(12));
        message.add(emptyHint);
        JPanel emptyActions = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 0));
        emptyActions.setOpaque(false);
        JButton chooseFilesButton = addButton(emptyActions, "Вибрати файли…", "Створити архів із вибраних файлів і тек", this::addFiles, true);
        JButton openEmptyButton = addButton(emptyActions, "Відкрити архів…", "Відкрити готовий архів", this::openArchive, false);
        message.add(Box.createVerticalStrut(20));
        message.add(emptyActions);
        dropZone.setPreferredSize(new Dimension(680, 220));
        dropZone.add(message);
        empty.add(dropZone);
        content.add(empty, "empty");
        ((CardLayout) content.getLayout()).show(content, "empty");
        TransferHandler fileDrop = new TransferHandler() {
            @Override public boolean canImport(TransferSupport support) {
                if (busy || !support.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return false;
                if (support.isDrop()) support.setDropAction(COPY);
                return true;
            }

            @Override public boolean importData(TransferSupport support) {
                if (!canImport(support)) return false;
                try {
                    @SuppressWarnings("unchecked")
                    List<java.io.File> dropped = (List<java.io.File>) support.getTransferable()
                            .getTransferData(DataFlavor.javaFileListFlavor);
                    List<Path> paths = dropped.stream().map(java.io.File::toPath).toList();
                    if (paths.isEmpty()) return false;
                    if (service.archive() == null) {
                        if (paths.size() == 1 && Files.isRegularFile(paths.get(0)) && isArchiveFile(paths.get(0))) {
                            Path archive = paths.get(0);
                            work("Відкриття архіву", () -> { service.open(archive); return "Відкрито: " + archive; }, true);
                        } else {
                            Path target = chooseArchiveForDrop(paths);
                            if (target == null) return false;
                            work("Архівування файлів", () -> createArchiveFromDrop(target, paths), true);
                        }
                    } else {
                        Path directory = currentFolder;
                        search.setText("");
                        work("Додавання файлів", () -> { service.add(paths, directory); return "Додано елементів: " + paths.size(); }, true);
                    }
                    return true;
                } catch (Exception e) {
                    appearance.error("Не вдалося отримати файли: " + e.getMessage());
                    return false;
                }
            }
        };
        for (JComponent target : List.of(content, listView, listHeader, listLabels, listTitle, listHint,
                scrollPane, scrollPane.getViewport(), table, empty, dropZone, message, dropIcon, emptyTitle, emptyHint,
                emptyActions, chooseFilesButton, openEmptyButton))
            target.setTransferHandler(fileDrop);
        content.setBackground(BACKGROUND);
        content.setBorder(new EmptyBorder(12, 16, 12, 16));
        root.add(content, BorderLayout.CENTER);
        status.setFont(FONT.deriveFont(12f));
        status.setForeground(MUTED);
        status.setOpaque(false);
        status.setBackground(SURFACE);
        footerPanel = new JPanel(new BorderLayout(16, 0));
        footerPanel.add(status, BorderLayout.CENTER);
        JPanel footerDetails = new JPanel(new FlowLayout(FlowLayout.RIGHT, 14, 0));
        selectionSummary = new JLabel("");
        selectionSummary.setFont(FONT.deriveFont(12f));
        footerDetails.add(selectionSummary);
        operationProgress = new JProgressBar();
        operationProgress.setPreferredSize(new Dimension(120, 6));
        operationProgress.setBorderPainted(false);
        operationProgress.setUI(new BasicProgressBarUI() {
            @Override protected void paintIndeterminate(Graphics graphics, JComponent component) {
                graphics.setColor(DROP);
                graphics.fillRect(0, 0, component.getWidth(), component.getHeight());
                java.awt.Rectangle box = getBox(new java.awt.Rectangle());
                if (box != null) {
                    graphics.setColor(ACCENT);
                    graphics.fillRoundRect(box.x, box.y, box.width, box.height, 6, 6);
                }
            }
        });
        footerDetails.add(operationProgress);
        copyAddressButton = styledButton("Копіювати адресу", false);
        copyAddressButton.addActionListener(e -> {
            if (receivingAddresses != null && new PeerDialogs(appearance).copyReceivingAddress(receivingAddresses))
                status.setText("Адресу приймача скопійовано. Очікування відправника…");
        });
        footerDetails.add(copyAddressButton);
        cancelTransferButton = styledButton("Скасувати передавання", false);
        cancelTransferButton.addActionListener(e -> {
            cancelTransferButton.setEnabled(false);
            if (activeTransfer != null) activeTransfer.cancel();
        });
        footerDetails.add(cancelTransferButton);
        footerPanel.add(footerDetails, BorderLayout.EAST);
        root.add(footerPanel, BorderLayout.SOUTH);
        installBrowserActions();
        installShortcuts();
        applyTheme();
        updateControls();
        return root;
    }

    private JPanel createTitleBar() {
        JPanel bar = new JPanel(new BorderLayout());
        titleBar = bar;
        bar.setBackground(SURFACE);
        bar.setPreferredSize(new Dimension(0, 36));
        bar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, DIVIDER));
        JLabel caption = new JLabel("Архіватор");
        titleLabel = caption;
        caption.setBorder(new EmptyBorder(0, 16, 0, 10));
        caption.setFont(FONT.deriveFont(13f));
        caption.setForeground(TEXT);
        caption.putClientProperty("emphasis", true);
        bar.add(caption, BorderLayout.WEST);
        bar.add(menuBar, BorderLayout.CENTER);
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        controls.setBackground(SURFACE);
        controls.add(chromeButton("minimize", () -> setState(JFrame.ICONIFIED)));
        maximizeButton = chromeButton("maximize", this::toggleMaximized);
        controls.add(maximizeButton);
        controls.add(chromeButton("close", () -> dispatchEvent(
                new java.awt.event.WindowEvent(this, java.awt.event.WindowEvent.WINDOW_CLOSING))));
        bar.add(controls, BorderLayout.EAST);
        MouseAdapter drag = new MouseAdapter() {
            private Point origin;
            @Override public void mousePressed(MouseEvent event) {
                origin = SwingUtilities.isLeftMouseButton(event)
                        ? SwingUtilities.convertPoint(event.getComponent(), event.getPoint(), Main.this) : null;
            }
            @Override public void mouseDragged(MouseEvent event) {
                if (origin != null && getExtendedState() == JFrame.NORMAL) {
                    Point screen = event.getLocationOnScreen();
                    setLocation(screen.x - origin.x, screen.y - origin.y);
                }
            }
            @Override public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event)) toggleMaximized();
            }
        };
        bar.addMouseListener(drag);
        bar.addMouseMotionListener(drag);
        caption.addMouseListener(drag);
        caption.addMouseMotionListener(drag);
        menuBar.addMouseListener(drag);
        menuBar.addMouseMotionListener(drag);
        return bar;
    }

    private void toggleMaximized() {
        if ((getExtendedState() & JFrame.MAXIMIZED_BOTH) == JFrame.MAXIMIZED_BOTH) {
            setExtendedState(JFrame.NORMAL);
        } else {
            java.awt.GraphicsConfiguration screen = getGraphicsConfiguration();
            java.awt.Rectangle bounds = new java.awt.Rectangle(screen.getBounds());
            java.awt.Insets insets = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(screen);
            bounds.x += insets.left;
            bounds.y += insets.top;
            bounds.width -= insets.left + insets.right;
            bounds.height -= insets.top + insets.bottom;
            setMaximizedBounds(bounds);
            setExtendedState(JFrame.MAXIMIZED_BOTH);
        }
    }

    private JButton chromeButton(String command, Runnable action) {
        JButton button = new JButton() {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                boolean hover = getModel().isRollover() || getModel().isPressed();
                g.setColor(hover ? command.equals("close") ? new Color(196, 55, 64) : BUTTON_HOVER : SURFACE);
                g.fillRect(0, 0, getWidth(), getHeight());
                g.setColor(hover && command.equals("close") ? Color.WHITE : TEXT);
                g.setStroke(new BasicStroke(1.4f));
                int x = (getWidth() - 11) / 2;
                int y = (getHeight() - 11) / 2;
                switch (command) {
                    case "minimize" -> g.drawLine(x, y + 7, x + 11, y + 7);
                    case "maximize" -> {
                        if (Boolean.TRUE.equals(getClientProperty("maximized"))) {
                            g.drawRect(x + 3, y, 8, 8);
                            g.setColor(hover ? BUTTON_HOVER : SURFACE);
                            g.fillRect(x, y + 3, 8, 8);
                            g.setColor(TEXT);
                            g.drawRect(x, y + 3, 8, 8);
                        } else g.drawRect(x, y, 11, 11);
                    }
                    case "close" -> {
                        g.drawLine(x, y, x + 11, y + 11);
                        g.drawLine(x + 11, y, x, y + 11);
                    }
                    default -> throw new IllegalArgumentException(command);
                }
                if (isFocusOwner()) g.drawRoundRect(4, 4, getWidth() - 9, getHeight() - 9, 4, 4);
                g.dispose();
            }
        };
        String hint = switch (command) {
            case "minimize" -> "Згорнути";
            case "maximize" -> "Розгорнути";
            case "close" -> "Закрити";
            default -> throw new IllegalArgumentException(command);
        };
        button.setToolTipText(hint);
        button.getAccessibleContext().setAccessibleName(hint);
        button.setName(command);
        button.setBorder(new EmptyBorder(0, 0, 0, 0));
        button.setPreferredSize(new Dimension(44, 35));
        button.setFocusPainted(false);
        button.setContentAreaFilled(false);
        button.setBorderPainted(false);
        button.setRolloverEnabled(true);
        button.setCursor(new java.awt.Cursor(java.awt.Cursor.HAND_CURSOR));
        button.addActionListener(event -> action.run());
        chromeButtons.add(button);
        return button;
    }

    private void applyTheme() {
        setPalette(darkMode);
        installDialogTheme();
        themeButton.setText(darkMode ? "Світла тема" : "Темна тема");
        recolor(root);
        root.setBorder(BorderFactory.createLineBorder(DIVIDER));
        titleBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, DIVIDER));
        for (JButton button : chromeButtons) { button.setForeground(TEXT); button.setBackground(SURFACE); }
        menuBar.setBorder(null);
        actionBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, DIVIDER), new EmptyBorder(6, 9, 6, 12)));
        addressBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, DIVIDER), new EmptyBorder(6, 18, 6, 18)));
        listView.setBorder(null);
        dropZone.setBorder(null);
        search.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(DIVIDER), new EmptyBorder(3, 8, 3, 8)));
        status.setBorder(null);
        footerPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, DIVIDER), new EmptyBorder(5, 14, 5, 14)));
        for (JPopupMenu menu : List.of(compressionMenu, formatMenu, toolsMenu, fileMenu, contextMenu))
            stylePopup(menu);
        root.revalidate();
        root.repaint();
    }

    private void recolor(java.awt.Component component) {
        if (component instanceof JPanel panel) {
            panel.setBackground(panel == root || panel == content || panel == empty ? BACKGROUND
                    : panel == dropZone ? DROP : panel == tableCorner ? TABLE_HEADER : SURFACE);
        } else if (component instanceof JLabel label) {
            label.setForeground(label == dropIcon ? ACCENT
                    : label == currentArchive || label == emptyTitle || label == listTitle
                    || Boolean.TRUE.equals(label.getClientProperty("emphasis")) ? TEXT : MUTED);
            if (label == status) label.setBackground(SURFACE);
        } else if (component == table) {
            table.setBackground(BACKGROUND);
            table.setForeground(TEXT);
            table.setSelectionBackground(SELECTION);
            table.setSelectionForeground(TEXT);
            table.setGridColor(DIVIDER);
            table.getTableHeader().setBackground(TABLE_HEADER);
        } else if (component == search || component == archiveLocation) {
            JTextField field = (JTextField) component;
            field.setBackground(DROP);
            field.setForeground(component == archiveLocation ? MUTED : TEXT);
            field.setCaretColor(TEXT);
            field.setSelectionColor(SELECTION);
            field.setSelectedTextColor(TEXT);
        } else if (component instanceof JScrollPane pane) {
            pane.getViewport().setBackground(BACKGROUND);
        }
        if (component instanceof java.awt.Container container)
            for (java.awt.Component child : container.getComponents()) recolor(child);
    }

    private void styleTable() {
        table.setFont(FONT);
        table.setRowHeight(28);
        table.setShowHorizontalLines(false);
        table.setShowVerticalLines(false);
        table.setIntercellSpacing(new Dimension(0, 0));
        table.setFillsViewportHeight(true);
        table.setBackground(BACKGROUND);
        table.setSelectionBackground(SELECTION);
        table.setSelectionForeground(TEXT);
        table.getTableHeader().setPreferredSize(new Dimension(0, 30));
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setDefaultRenderer(new DefaultTableCellRenderer() {
            @Override public java.awt.Component getTableCellRendererComponent(JTable owner, Object value,
                    boolean selected, boolean focus, int row, int column) {
                super.getTableCellRendererComponent(owner, value, selected, focus, row, column);
                setOpaque(true);
                setBackground(TABLE_HEADER);
                setForeground(MUTED);
                setFont(FONT);
                setHorizontalAlignment(column == 2 ? RIGHT : LEFT);
                setHorizontalTextPosition(LEFT);
                setIcon(null);
                if (owner.getRowSorter() != null && !owner.getRowSorter().getSortKeys().isEmpty()) {
                    var key = owner.getRowSorter().getSortKeys().get(0);
                    if (key.getColumn() == owner.convertColumnIndexToModel(column))
                        setIcon(sortIcon(key.getSortOrder() == javax.swing.SortOrder.ASCENDING));
                }
                setIconTextGap(7);
                setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createMatteBorder(0, 0, 1, 0, DIVIDER), new EmptyBorder(0, 12, 0, 12)));
                return this;
            }
        });
        DefaultTableCellRenderer cells = new DefaultTableCellRenderer() {
            @Override public java.awt.Component getTableCellRendererComponent(JTable owner, Object value,
                    boolean selected, boolean focus, int row, int column) {
                super.getTableCellRendererComponent(owner, value, selected, focus, row, column);
                setBackground(selected ? owner.getSelectionBackground() : row % 2 == 0 ? BACKGROUND : ROW_ALT);
                setForeground(selected ? TEXT : column == 0 ? TEXT : MUTED);
                setFont(FONT);
                setBorder(new EmptyBorder(0, 14, 0, 14));
                setIcon(null);
                setToolTipText(null);
                if (column == 0) {
                    int modelRow = owner.convertRowIndexToModel(row);
                    boolean folder = "Тека".equals(owner.getModel().getValueAt(modelRow, 1));
                    setIcon(folder ? FOLDER_ICON : FILE_ICON);
                    setIconTextGap(9);
                    setToolTipText(String.valueOf(value));
                    if (search.getText().isBlank()) setText(Path.of(String.valueOf(value)).getFileName().toString());
                } else if (column == 2 && value instanceof Long bytes) {
                    setText(formatBytes(bytes));
                    setToolTipText(bytes + " байт");
                }
                setHorizontalAlignment(column == 2 ? RIGHT : LEFT);
                return this;
            }
        };
        table.setDefaultRenderer(Object.class, cells);
        table.setDefaultRenderer(Long.class, cells);
        table.getColumnModel().getColumn(0).setPreferredWidth(600);
        table.getColumnModel().getColumn(1).setPreferredWidth(90);
        table.getColumnModel().getColumn(2).setPreferredWidth(120);
        table.getColumnModel().getColumn(3).setPreferredWidth(180);
        table.getColumnModel().getColumn(0).setMinWidth(180);
        table.getColumnModel().getColumn(1).setMinWidth(80);
        table.getColumnModel().getColumn(2).setMinWidth(90);
        table.getColumnModel().getColumn(3).setMinWidth(170);
    }

    private JButton addButton(JPanel panel, String title, String hint, Runnable action, boolean primary) {
        JButton button = styledButton(title, primary);
        button.setToolTipText(hint);
        button.addActionListener(e -> action.run());
        panel.add(button);
        buttons.add(button);
        return button;
    }

    private JMenuItem addTool(JPopupMenu menu, String title, Runnable action) {
        JMenuItem item = new JMenuItem(title);
        item.setFont(FONT);
        item.setBorder(new EmptyBorder(5, 12, 5, 16));
        String shortcut = switch (title) {
            case "Новий архів" -> "control N";
            case "Відкрити архів" -> "control O";
            case "Закрити архів" -> "control W";
            case "Перевірити архів" -> "control T";
            case "Перейменувати…" -> "F2";
            default -> null;
        };
        if (shortcut != null) item.setAccelerator(KeyStroke.getKeyStroke(shortcut));
        item.addActionListener(e -> action.run());
        menu.add(item);
        buttons.add(item);
        return item;
    }

    private void filterRows() {
        String query = search.getText().trim().toLowerCase(Locale.ROOT);
        sorter.setRowFilter(new RowFilter<>() {
            public boolean include(Entry<? extends DefaultTableModel, ? extends Integer> entry) {
                String path = entry.getStringValue(0);
                if (!query.isEmpty()) return path.toLowerCase(Locale.ROOT).contains(query);
                Path parent = Path.of(path).getParent();
                return Objects.equals(parent == null ? Path.of("") : parent, currentFolder);
            }
        });
        int visible = table.getRowCount();
        countLabel.setText(query.isEmpty() ? "Елементів: " + visible
                : visible == 0 ? "Нічого не знайдено" : "Знайдено: " + visible);
        countLabel.setToolTipText(query.isEmpty() ? "Вміст поточної теки" : "Пошук у всьому архіві");
        folderLocation.setText(query.isEmpty() ? "/" + currentFolder.toString().replace('\\', '/') : "Пошук у всьому архіві");
        folderLocation.setToolTipText(folderLocation.getText());
        updateNavigationControls();
        table.repaint();
    }

    private void navigateTo(Path folder) {
        if (busy) return;
        Path target = folder.normalize();
        if (!target.toString().isEmpty() && rows.stream().noneMatch(item -> item instanceof ArchiveItem.FolderItem
                && item.relativePath().equals(target))) return;
        currentFolder = target;
        table.clearSelection();
        search.setText("");
        filterRows();
    }

    private void navigateUp() {
        if (!search.getText().isBlank()) navigateTo(currentFolder);
        else navigateTo(currentFolder.getParent() == null ? Path.of("") : currentFolder.getParent());
    }

    private void updateNavigationControls() {
        boolean canLeave = !busy && service.archive() != null
                && (!currentFolder.toString().isEmpty() || !search.getText().isBlank());
        folderUpButton.setEnabled(canLeave);
        folderRootButton.setEnabled(canLeave);
    }

    private void updateSelectionSummary() {
        int selected = table.getSelectedRowCount();
        long size = 0;
        int folders = 0;
        for (int view : table.getSelectedRows()) {
            int row = table.convertRowIndexToModel(view);
            if (row < rows.size()) {
                if (rows.get(row) instanceof ArchiveItem.FileItem file) size += file.size();
                else folders++;
            }
        }
        selectionSummary.setText(selected == 0 ? archiveStatistics : "Вибрано: " + selected
                + (folders == 0 ? " · " + formatBytes(size) : " · тек: " + folders));
    }

    private void installBrowserActions() {
        contextEnter = addTool(contextMenu, "Відкрити теку", () -> {
            int view = table.getSelectedRow();
            if (view >= 0) {
                ArchiveItem item = rows.get(table.convertRowIndexToModel(view));
                if (item instanceof ArchiveItem.FolderItem) navigateTo(item.relativePath());
            }
        });
        contextMenu.addSeparator();
        contextUnpack = addTool(contextMenu, "Розпакувати весь архів…", this::extract);
        contextVerify = addTool(contextMenu, "Перевірити архів", this::test);
        contextDate = addTool(contextMenu, "Змінити дату…", this::editDate);
        contextRename = addTool(contextMenu, "Перейменувати…", this::renameEntry);
        contextRemove = addTool(contextMenu, "Видалити вибране…", this::removeFiles);
        table.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                if (busy || event.getClickCount() != 2 || !SwingUtilities.isLeftMouseButton(event)) return;
                int view = table.rowAtPoint(event.getPoint());
                if (view >= 0) {
                    ArchiveItem item = rows.get(table.convertRowIndexToModel(view));
                    if (item instanceof ArchiveItem.FolderItem) navigateTo(item.relativePath());
                }
            }
            private void popup(MouseEvent event) {
                if (!event.isPopupTrigger() || busy || service.archive() == null) return;
                int view = table.rowAtPoint(event.getPoint());
                configureContextMenu(view);
                contextMenu.show(table, event.getX(), event.getY());
            }
            @Override public void mousePressed(MouseEvent event) { popup(event); }
            @Override public void mouseReleased(MouseEvent event) { popup(event); }
        });
    }

    private void configureContextMenu(int view) {
        if (view < 0) table.clearSelection();
        else if (!table.isRowSelected(view)) table.setRowSelectionInterval(view, view);
        int selected = table.getSelectedRowCount();
        boolean opened = service.archive() != null && !busy;
        contextEnter.setEnabled(opened && selected == 1 && rows.get(table.convertRowIndexToModel(table.getSelectedRow()))
                instanceof ArchiveItem.FolderItem);
        contextUnpack.setEnabled(opened);
        contextVerify.setEnabled(opened);
        contextDate.setEnabled(opened && selected == 1);
        contextRename.setEnabled(opened && selected == 1);
        contextRemove.setEnabled(opened && selected > 0);
    }

    private void installShortcuts() {
        bindKey(root, "control N", this::createArchive, JComponent.WHEN_IN_FOCUSED_WINDOW);
        bindKey(root, "control O", this::openArchive, JComponent.WHEN_IN_FOCUSED_WINDOW);
        bindKey(root, "control W", this::closeArchive, JComponent.WHEN_IN_FOCUSED_WINDOW);
        bindKey(root, "control F", () -> search.requestFocusInWindow(), JComponent.WHEN_IN_FOCUSED_WINDOW);
        bindKey(root, "control E", () -> { if (service.archive() != null) extract(); }, JComponent.WHEN_IN_FOCUSED_WINDOW);
        bindKey(root, "control T", () -> { if (service.archive() != null) test(); }, JComponent.WHEN_IN_FOCUSED_WINDOW);
        bindKey(table, "INSERT", this::addFiles, JComponent.WHEN_FOCUSED);
        bindKey(table, "DELETE", () -> { if (service.archive() != null) removeFiles(); }, JComponent.WHEN_FOCUSED);
        bindKey(table, "F2", this::renameEntry, JComponent.WHEN_FOCUSED);
        bindKey(table, "BACK_SPACE", this::navigateUp, JComponent.WHEN_FOCUSED);
        bindKey(table, "alt UP", this::navigateUp, JComponent.WHEN_FOCUSED);
        bindKey(table, "alt HOME", () -> navigateTo(Path.of("")), JComponent.WHEN_FOCUSED);
        bindKey(search, "ESCAPE", () -> search.setText(""), JComponent.WHEN_FOCUSED);
    }

    private void bindKey(JComponent component, String key, Runnable action, int condition) {
        component.getInputMap(condition).put(KeyStroke.getKeyStroke(key), key);
        component.getActionMap().put(key, new AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent event) { if (!busy) action.run(); }
        });
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " Б";
        String[] units = {"КіБ", "МіБ", "ГіБ", "ТіБ"};
        double size = bytes;
        int unit = -1;
        do { size /= 1024; unit++; } while (size >= 1024 && unit < units.length - 1);
        return String.format(Locale.forLanguageTag("uk-UA"), "%.1f %s", size, units[unit]);
    }

    private static boolean isArchiveFile(Path path) {
        return ArchiveFormat.from(path) != null;
    }

    private void selectArchiveFormat(ArchiveFormat format) {
        selectedArchiveFormat = format;
        formatButton.setText("Формат: " + format.label);
        formatButton.setToolTipText(format.limits());
        updateNewArchiveHints();
    }

    private void updateNewArchiveHints() {
        if (service.archive() != null) return;
        emptyTitle.setText("Створіть архів " + selectedArchiveFormat.label);
        emptyHint.setText("Перетягніть файли чи теки для створення " + selectedArchiveFormat.label
                + ". Готовий архів відкриється.");
        status.setText("Формат нового архіву: " + selectedArchiveFormat.label
                + ". Перетягніть файли або відкрийте архів.");
    }

    private JFileChooser archiveChooser(Path directory) {
        JFileChooser chooser = appearance.fileChooser(directory);
        chooser.setDialogTitle("Створити архів — ZIP, TAR.GZ, RAR або ACE");
        chooser.setAcceptAllFileFilterUsed(false);
        for (ArchiveFormat format : ArchiveFormat.values()) chooser.addChoosableFileFilter(format.filter);
        chooser.setFileFilter(selectedArchiveFormat.filter);
        return chooser;
    }

    private ArchiveFormat chooserFormat(JFileChooser chooser) {
        for (ArchiveFormat format : ArchiveFormat.values())
            if (chooser.getFileFilter() == format.filter) return format;
        return selectedArchiveFormat;
    }

    static Path defaultDropArchive(List<Path> paths, ArchiveFormat format) {
        Path first = paths.get(0).toAbsolutePath().normalize();
        Path destinationDirectory = first.getParent() != null ? first.getParent() : Path.of(System.getProperty("user.home"));
        String name = "Новий архів";
        if (paths.size() == 1 && first.getFileName() != null) {
            String sourceName = first.getFileName().toString();
            int dot = sourceName.lastIndexOf('.');
            name = !Files.isDirectory(first) && dot > 0 ? sourceName.substring(0, dot) : sourceName;
        }
        return destinationDirectory.resolve(name + format.suffix);
    }

    static Path archiveTarget(Path requested, List<Path> sources, ArchiveFormat format) throws IOException {
        if (requested.getFileName() == null) throw new IOException("Укажіть назву архіву.");
        Path target = format.withExtension(requested).toAbsolutePath().normalize();
        if (Files.exists(target)) throw new IOException("Файл архіву вже існує. Оберіть іншу назву.");
        for (Path source : sources)
            if (Files.isDirectory(source) && target.startsWith(source.toAbsolutePath().normalize()))
                throw new IOException("Збережіть архів поза текою, яку архівуєте.");
        return target;
    }

    private Path chooseArchiveForDrop(List<Path> paths) {
        Path suggested = defaultDropArchive(paths, selectedArchiveFormat);
        JFileChooser chooser = archiveChooser(suggested.getParent());
        chooser.setSelectedFile(suggested.toFile());
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return null;
        try {
            ArchiveFormat format = chooserFormat(chooser);
            Path target = archiveTarget(chooser.getSelectedFile().toPath(), paths, format);
            selectArchiveFormat(format);
            return target;
        } catch (IOException failure) {
            appearance.error(failure.getMessage());
            return null;
        }
    }

    private String createArchiveFromDrop(Path target, List<Path> paths) throws IOException {
        service.createWithFiles(target, paths);
        return "Створено " + ArchiveFormat.from(target).label + ": " + target + "\nДодано елементів: " + paths.size();
    }

    private void updateControls() {
        boolean opened = service.archive() != null;
        int selected = table.getSelectedRowCount();
        buttons.forEach(button -> button.setEnabled(!busy));
        removeButton.setEnabled(!busy && opened && selected > 0);
        dateButton.setEnabled(!busy && opened && selected == 1);
        contextRename.setEnabled(!busy && opened && selected == 1);
        extractButton.setEnabled(!busy && opened);
        testButton.setEnabled(!busy && opened);
        testActionButton.setEnabled(!busy && opened);
        checksumButton.setEnabled(!busy && opened);
        splitButton.setEnabled(!busy && opened);
        copyZipButton.setEnabled(!busy && opened);
        localPeerButton.setEnabled(!busy && opened);
        closeArchiveButton.setEnabled(!busy && opened);
        archiveCloseButton.setEnabled(!busy && opened);
        addressBar.setVisible(opened);
        compressionButton.setText("Стиснення: " + selectedCompression);
        formatButton.setToolTipText(selectedArchiveFormat.limits());
        if (!busy) updateNewArchiveHints();
        updateNavigationControls();
        updateSelectionSummary();
        operationProgress.setIndeterminate(busy);
        operationProgress.setVisible(busy);
        copyAddressButton.setVisible(receivingAddresses != null && !receivingAddresses.isEmpty());
        cancelTransferButton.setVisible(busy && activeTransfer != null);
        cancelTransferButton.setEnabled(activeTransfer != null && !activeTransfer.cancelled());
    }

    private void createArchive() {
        JFileChooser chooser = archiveChooser(null);
        chooser.setSelectedFile(new java.io.File("Новий архів"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path target;
        try {
            ArchiveFormat format = chooserFormat(chooser);
            target = archiveTarget(chooser.getSelectedFile().toPath(), List.of(), format);
            selectArchiveFormat(format);
        } catch (IOException failure) {
            appearance.error(failure.getMessage());
            return;
        }
        work("Створення архіву", () -> {
            service.create(target);
            return "Створено: " + target;
        }, true);
    }

    private void openArchive() {
        JFileChooser chooser = appearance.fileChooser(null);
        chooser.setDialogTitle("Відкрити архів");
        chooser.setFileFilter(new FileNameExtensionFilter("Архіви (*.zip, *.tar.gz, *.rar, *.ace)",
                "zip", "gz", "rar", "ace"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            Path target = chooser.getSelectedFile().toPath();
            work("Відкриття архіву", () -> { service.open(target); return "Відкрито: " + target; }, true);
        }
    }

    private void closeArchive() {
        if (service.archive() != null) work("Закриття архіву", () -> {
            service.close();
            return "Архів закрито. Можна створити новий перетягуванням файлів.";
        }, true);
    }

    private void addFiles() {
        JFileChooser chooser = appearance.fileChooser(null);
        chooser.setDialogTitle(service.archive() == null ? "Вибрати файли й теки для нового архіву" : "Додати файли й теки");
        chooser.setMultiSelectionEnabled(true);
        chooser.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            List<Path> files = java.util.Arrays.stream(chooser.getSelectedFiles()).map(java.io.File::toPath).toList();
            if (files.isEmpty()) return;
            if (service.archive() == null) {
                Path target = chooseArchiveForDrop(files);
                if (target != null) work("Створення архіву", () -> createArchiveFromDrop(target, files), true);
            } else {
                Path directory = currentFolder;
                search.setText("");
                work("Додавання", () -> { service.add(files, directory); return "Додано елементів: " + files.size(); }, true);
            }
        }
    }

    private void removeFiles() {
        if (!opened()) return;
        List<Path> selected = selectedPaths();
        if (selected.isEmpty()) return;
        if (appearance.showOptions("Видалити елементи", new JLabel("Видалити вибрані елементи з архіву?"),
                null, "Видалити", "Скасувати") == 0)
            work("Видалення", () -> { service.remove(selected); return "Видалено елементів: " + selected.size(); }, true);
    }

    private void editDate() {
        if (!opened()) return;
        List<Path> selected = selectedPaths();
        if (selected.size() != 1) { appearance.error("Виберіть один елемент."); return; }
        int row = table.convertRowIndexToModel(table.getSelectedRow());
        String value = appearance.promptText("Змінити дату й час", "Дата й час зміни вибраного елемента",
                "Формат: рррр-мм-дд гг:хх:сс", dateFormat.format(rows.get(row).modified()), "Зберегти");
        if (value == null) return;
        try {
            DateTimeFormatter inputFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
                    .withResolverStyle(java.time.format.ResolverStyle.STRICT);
            Instant instant = java.time.LocalDateTime.parse(value.trim(), inputFormat)
                    .atZone(ZoneId.systemDefault()).toInstant();
            work("Зміна метаданих", () -> { service.setModified(selected.get(0), instant); return "Дату змінено."; }, true);
        } catch (RuntimeException e) { appearance.error("Невірна дата. Формат: рррр-мм-дд гг:хх:сс."); }
    }

    private void renameEntry() {
        if (busy || service.archive() == null || table.getSelectedRowCount() != 1) return;
        Path selected = selectedPaths().get(0);
        String before = selected.getFileName().toString();
        String name = appearance.promptText("Перейменувати елемент", "Нова назва",
                "Введіть лише назву, без шляху.", before, "Зберегти");
        if (name == null || name.equals(before)) return;
        work("Перейменування", () -> {
            service.rename(selected, name);
            return "Перейменовано: " + name;
        }, true);
    }

    private void saveAsZip() {
        if (!opened()) return;
        JFileChooser chooser = appearance.fileChooser(null);
        chooser.setDialogTitle("Зберегти копію архіву як ZIP");
        String source = service.archive().getFileName().toString();
        int dot = source.toLowerCase(Locale.ROOT).endsWith(".tar.gz") ? source.length() - 7 : source.lastIndexOf('.');
        chooser.setSelectedFile(service.archive().resolveSibling((dot > 0 ? source.substring(0, dot) : source) + ".zip").toFile());
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path target = chooser.getSelectedFile().toPath();
        if (!target.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"))
            target = target.resolveSibling(target.getFileName() + ".zip");
        Path output = target;
        work("Створення ZIP-копії", () -> "Копію збережено: " + service.saveAsZip(output), false);
    }

    private void extract() {
        if (!opened()) return;
        Path directory = chooseDirectory("Тека розпакування");
        if (directory != null) work("Розпакування", () -> { service.extract(directory); return "Розпаковано до: " + directory; }, false);
    }

    private void test() {
        if (opened()) work("Тестування", () -> { service.test(); return "Тест пройдено: пошкоджень не виявлено."; }, false);
    }

    private void checksum() {
        if (!opened()) return;
        String expected = appearance.promptText("Обчислити або звірити SHA-256", "Очікуваний SHA-256",
                "Залиште поле порожнім, щоб обчислити SHA-256.", "", "Продовжити");
        if (expected == null) return;
        work("Перевірка SHA-256", () -> {
            String actual = service.checksumOrCompute(expected.trim());
            return expected.isBlank() ? "SHA-256: " + actual : "SHA-256 збігається: " + actual;
        }, false, true);
    }

    private void split() {
        if (!opened()) return;
        String value = appearance.promptText("Поділити архів на частини", "Розмір частини у МіБ",
                null, "10", "Поділити");
        if (value == null) return;
        try {
            long bytes = Math.multiplyExact(Long.parseLong(value.trim()), 1024L * 1024);
            work("Поділ архіву", () -> "Створено файлів: " + service.split(bytes).size(), false);
        } catch (NumberFormatException | ArithmeticException e) { appearance.error("Введіть додатне ціле число МіБ."); }
    }

    private void join() {
        JFileChooser chooser = appearance.fileChooser(null);
        chooser.setDialogTitle("Вибрати опис частин");
        chooser.setFileFilter(new FileNameExtensionFilter("Опис частин (*.txt)", "txt"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path directory = chooseDirectory("Тека відновленого архіву");
        if (directory != null) work("Збирання частин", () -> "Зібрано: "
                + ArchiveService.join(chooser.getSelectedFile().toPath(), directory), false);
    }

    private void showFormatLimits() {
        StringBuilder text = new StringBuilder();
        for (ArchiveFormat format : ArchiveFormat.values())
            text.append(format.label).append(": ").append(format.limits()).append('\n');
        text.append("\nПотрібне місце для розпакованих даних і тимчасових файлів.\n")
                .append("Поділ: ціла кількість МіБ, до 9999 частин.\n")
                .append("P2P: ").append(peerLimitLabel());
        appearance.showResult(text.toString());
    }

    private String peerLimitLabel() {
        return peerOptions.maxBytes() == 0 ? "межу розміру не задано" : "до " + formatBytes(peerOptions.maxBytes());
    }

    private void configurePeer() {
        JTextField maximum = new JTextField(Long.toString(peerOptions.maxBytes() / (1L << 30)), 10);
        JTextField idle = new JTextField(Integer.toString(peerOptions.idleSeconds()), 10);
        JPanel fields = new JPanel(new GridLayout(0, 1, 0, 12));
        fields.setOpaque(false);
        fields.add(appearance.dialogField("Межа приймання у ГіБ (0 — без межі)", maximum));
        fields.add(appearance.dialogField("Очікування без поступу, секунд (1–3600)", idle));
        if (appearance.showOptions("Параметри передавання", fields, maximum, "Застосувати", "Скасувати") != 0) return;
        try {
            long bytes = Math.multiplyExact(Long.parseLong(maximum.getText().trim()), 1L << 30);
            peerOptions = new PeerTransfer.Options(bytes, Integer.parseInt(idle.getText().trim()));
        } catch (IllegalArgumentException | ArithmeticException error) {
            appearance.error("Введіть невід’ємну цілу межу у ГіБ і час від 1 до 3600 секунд.");
        }
    }

    private boolean confirmReceive(Path directory) {
        try {
            long free = Files.getFileStore(directory).getUsableSpace();
            return appearance.showOptions("Прийняти в цю теку",
                    new JLabel("Вільно: " + formatBytes(free) + ". " + peerLimitLabel() + "."),
                    null, "Продовжити", "Скасувати") == 0;
        } catch (IOException error) {
            appearance.error("Не вдалося перевірити місце у вибраній теці: " + error.getMessage());
            return false;
        }
    }

    private interface TransferOperation {
        String run(PeerTransfer.Control control) throws IOException;
    }

    private void transfer(String label, TransferOperation operation, boolean details) {
        PeerTransfer.Control control = new PeerTransfer.Control((done, total) ->
                SwingUtilities.invokeLater(() -> {
                    if (activeTransfer == null || activeTransfer.cancelled()) return;
                    operationProgress.setIndeterminate(false);
                    operationProgress.setValue(total == 0 ? 100 : (int)(100.0 * done / total));
                    status.setText(label + ": " + formatBytes(done) + " / " + formatBytes(total));
                }));
        activeTransfer = control;
        operationProgress.setValue(0);
        work(label, () -> operation.run(control), false, details);
    }

    private static String resumeMessage(long offset) {
        return offset > 0 ? "\nПродовжено з позиції " + formatBytes(offset) + "." : "";
    }

    private void localPeerTransfer() {
        if (!opened()) return;
        Path directory = chooseDirectory("Прийняти архів на цьому ПК");
        if (directory == null || !confirmReceive(directory)) return;
        Path file = service.archive();
        PeerTransfer.Options options = peerOptions;
        transfer("Локальне передавання P2P", control -> {
            PeerTransfer.Receipt receipt = PeerTransfer.transferLocally(file, directory, options, control);
            return "Архів передано на цьому ПК через 127.0.0.1.\nОтримано: " + receipt.file()
                    + resumeMessage(receipt.resumedAt()) + "\nSHA-256 збігається.";
        }, true);
    }

    private void peerDialog() {
        int choice = appearance.showOptions("Пряме передавання P2P", new JLabel("Оберіть режим прямого передавання"),
                null, "Надіслати", "Прийняти", "Скасувати");
        if (choice == 0) sendToReceiver();
        else if (choice == 1) receiveFromNetwork();
    }

    private void sendToReceiver() {
        if (!opened()) return;
        Path file = service.archive();
        String size;
        try { size = formatBytes(Files.size(file)); }
        catch (IOException error) { appearance.error("Не вдалося прочитати розмір архіву."); return; }
        PeerDiscovery.Endpoint address = new PeerDialogs(appearance).chooseReceiver(size);
        if (address == null) return;
        PeerTransfer.Options options = peerOptions;
        transfer("Передавання P2P", control -> "Архів передано."
                + resumeMessage(PeerTransfer.send(file, address.host(), address.port(), options, control)), true);
    }

    private void receiveFromNetwork() {
        Path directory = chooseDirectory("Тека отриманого архіву");
        if (directory == null || !confirmReceive(directory)) return;
        PeerTransfer.Options options = peerOptions;
        transfer("Приймання P2P", control -> {
            try (ServerSocket server = new ServerSocket(0)) {
                List<PeerDiscovery.Endpoint> addresses = PeerDiscovery.addresses(server.getLocalPort());
                try (DatagramSocket discovery = advertiseReceiver(server.getLocalPort())) {
                    SwingUtilities.invokeLater(() -> showReceivingAddress(control, addresses, discovery != null));
                    PeerTransfer.Receipt receipt = PeerTransfer.receiveOnce(server, directory, options, control, () -> {
                        if (discovery != null) discovery.close();
                        SwingUtilities.invokeLater(() -> {
                            receivingAddresses = null;
                            copyAddressButton.setVisible(false);
                            status.setText("З’єднано. Приймання архіву…");
                        });
                    });
                    return "Отримано: " + receipt.file() + resumeMessage(receipt.resumedAt());
                }
            }
        }, true);
    }

    private static DatagramSocket advertiseReceiver(int tcpPort) {
        try { return PeerDiscovery.advertise(tcpPort); }
        catch (IOException unavailable) { return null; }
    }

    private void showReceivingAddress(PeerTransfer.Control control, List<PeerDiscovery.Endpoint> addresses, boolean advertised) {
        if (activeTransfer != control || control.cancelled()) return;
        receivingAddresses = addresses;
        copyAddressButton.setVisible(!addresses.isEmpty());
        if (addresses.isEmpty()) status.setText("Локальної IPv4-адреси немає. Перевірте підключення до мережі.");
        else status.setText((advertised ? "Очікування відправника · " : "Пошук недоступний · ") + addresses.get(0));
        status.setToolTipText(status.getText());
    }

    private Path chooseDirectory(String title) {
        JFileChooser chooser = appearance.fileChooser(null);
        chooser.setDialogTitle(title);
        chooser.setApproveButtonText("Вибрати теку");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        return chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION ? chooser.getSelectedFile().toPath() : null;
    }

    private List<Path> selectedPaths() {
        List<Path> selected = new ArrayList<>();
        for (int view : table.getSelectedRows()) selected.add(rows.get(table.convertRowIndexToModel(view)).relativePath());
        return selected;
    }

    private boolean opened() { if (service.archive() == null) { appearance.error("Спочатку відкрийте архів."); return false; } return true; }
    private void refresh(List<ArchiveItem> entries) {
        Path archive = service.archive();
        if (!Objects.equals(shownArchive, archive)) {
            shownArchive = archive;
            currentFolder = Path.of("");
            search.setText("");
        }
        model.setRowCount(0); rows.clear();
        ArchiveItem.Statistics statistics = new ArchiveItem.Statistics();
        java.util.Set<String> folders = new java.util.HashSet<>();
        if (archive != null) for (ArchiveItem item : entries) {
            item.accept(statistics);
            rows.add(item);
            if (item instanceof ArchiveItem.FolderItem) folders.add(item.relativePath().toString());
            model.addRow(new Object[]{item.relativePath().toString(), item instanceof ArchiveItem.FolderItem ? "Тека" : "Файл",
                    item instanceof ArchiveItem.FileItem f ? f.size() : null, dateFormat.format(item.modified())});
        }
        if (!currentFolder.toString().isEmpty() && !folders.contains(currentFolder.toString())) currentFolder = Path.of("");
        sorter.setComparator(0, java.util.Comparator.comparingInt((Object path) -> folders.contains(String.valueOf(path)) ? 0 : 1)
                .thenComparing(String::valueOf, String.CASE_INSENSITIVE_ORDER));
        filterRows();
        boolean opened = archive != null;
        if (opened) {
            String name = archive.getFileName().toString();
            currentArchive.setText(name);
            currentArchive.setToolTipText(archive.toString());
            Path parent = archive.getParent();
            archivePath.setText(parent == null ? "Розташування: поточна тека"
                    : "Розташування: " + (parent.getFileName() == null ? parent : parent.getFileName()));
            archivePath.setToolTipText(archive.toString());
            archiveLocation.setText(archive.toString());
            archiveLocation.setCaretPosition(0);
            titleLabel.setText("Архіватор");
            titleLabel.setToolTipText("Архіватор — " + name);
            if (isDisplayable()) setTitle("Архіватор — " + name);
            listHint.setText("Відкрийте теку подвійним натисканням. Файли можна перетягнути сюди.");
            status.setText("Готово. Двічі натисніть теку, щоб відкрити її.");
            archiveStatistics = "Файлів: " + statistics.files() + " · Тек: " + statistics.folders() + " · " + formatBytes(statistics.bytes());
        } else {
            currentArchive.setText("Архів не відкрито");
            currentArchive.setToolTipText(null);
            archivePath.setText("Створіть новий архів або відкрийте наявний");
            archivePath.setToolTipText(null);
            archiveLocation.setText("");
            archiveStatistics = "";
            titleLabel.setText("Архіватор");
            titleLabel.setToolTipText(null);
            if (isDisplayable()) setTitle("Архіватор");
            status.setText("Перетягніть файл для створення ZIP або відкрийте готовий архів.");
        }
        emptyTitle.setText(opened ? "Архів порожній" : "Архів не відкрито");
        emptyHint.setText(opened
                    ? "Перетягніть файли чи теки сюди або натисніть «Додати файли й теки»."
                : "Перетягніть файл чи теку для створення ZIP або архів для відкриття.");
        ((CardLayout) content.getLayout()).show(content, opened && !rows.isEmpty() ? "table" : "empty");
        updateControls();
    }

    private void work(String label, Callable<String> operation, boolean updateTable) {
        work(label, operation, updateTable, false);
    }

    private void work(String label, Callable<String> operation, boolean updateTable, boolean details) {
        busy = true;
        updateControls();
        status.setText(label + "...");
        new SwingWorker<String, Void>() {
            private List<ArchiveItem> entries = List.of();

            protected String doInBackground() throws Exception {
                String result = operation.call();
                if (updateTable && service.archive() != null) entries = service.entries();
                return result;
            }
            protected void done() {
                String result;
                try {
                    result = get();
                    if (updateTable) refresh(entries);
                } catch (Exception e) {
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    boolean cancelled = activeTransfer != null && activeTransfer.cancelled();
                    activeTransfer = null;
                    receivingAddresses = null;
                    busy = false;
                    updateControls();
                    if (cancelled) {
                        status.setText("Передавання скасовано. Можна повторити в ту саму теку.");
                        status.setToolTipText(status.getText());
                        return;
                    }
                    String message = cause.getMessage() == null ? cause.toString() : cause.getMessage();
                    status.setText("Помилка: " + message.lines().findFirst().orElse(message));
                    status.setToolTipText(message);
                    appearance.error(message);
                    return;
                }
                activeTransfer = null;
                receivingAddresses = null;
                busy = false;
                updateControls();
                status.setText(result.lines().findFirst().orElse("Готово"));
                status.setToolTipText(result);
                if (details) appearance.showResult(result);
            }
        }.execute();
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            installDialogTheme();
            new Main().setVisible(true);
        });
    }
}
