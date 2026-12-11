package ua.kpi.archivator.ui;

import ua.kpi.archivator.network.PeerDiscovery;
import ua.kpi.archivator.network.PeerTransfer;

import javax.swing.DefaultListModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutionException;

import static ua.kpi.archivator.ui.ArchiveAppearance.BACKGROUND;
import static ua.kpi.archivator.ui.ArchiveAppearance.FONT;
import static ua.kpi.archivator.ui.ArchiveAppearance.SELECTION;
import static ua.kpi.archivator.ui.ArchiveAppearance.SURFACE;
import static ua.kpi.archivator.ui.ArchiveAppearance.TEXT;
import static ua.kpi.archivator.ui.ArchiveAppearance.styledButton;

final class PeerDialogs {
    private final ArchiveAppearance appearance;

    PeerDialogs(ArchiveAppearance appearance) { this.appearance = appearance; }

    PeerDiscovery.Endpoint chooseReceiver(String size) {
        DefaultListModel<PeerDiscovery.Receiver> model = new DefaultListModel<>();
        JList<PeerDiscovery.Receiver> receivers = new JList<>(model);
        receivers.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        receivers.setFont(FONT);
        receivers.setBackground(SURFACE);
        receivers.setForeground(TEXT);
        receivers.setSelectionBackground(SELECTION);
        DefaultListCellRenderer labels = new DefaultListCellRenderer();
        labels.putClientProperty("html.disable", Boolean.TRUE);
        receivers.setCellRenderer(labels);
        receivers.getAccessibleContext().setAccessibleName("Знайдені одержувачі");
        JScrollPane list = new JScrollPane(receivers);
        list.setPreferredSize(new Dimension(480, 128));

        JLabel status = new JLabel("На іншому ПК відкрийте «Прийняти».");
        JPanel header = new JPanel(new BorderLayout(0, 8));
        header.setOpaque(false);
        header.add(new JLabel("Розмір архіву: " + size), BorderLayout.NORTH);
        header.add(status, BorderLayout.SOUTH);
        JButton refresh = styledButton("Оновити", false);
        JButton manual = styledButton("Вставити адресу…", false);
        JButton send = styledButton("Надіслати", true);
        send.setEnabled(false);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        actions.setOpaque(false);
        actions.add(refresh);
        actions.add(manual);
        actions.add(send);

        JPanel body = new JPanel(new BorderLayout(0, 12));
        body.setBackground(BACKGROUND);
        body.setBorder(new EmptyBorder(16, 18, 14, 18));
        body.add(header, BorderLayout.NORTH);
        body.add(list, BorderLayout.CENTER);
        body.add(actions, BorderLayout.SOUTH);
        JDialog dialog = appearance.themedDialog("Знайти одержувача", body);
        dialog.getRootPane().setDefaultButton(send);
        PeerDiscovery.Endpoint[] choice = new PeerDiscovery.Endpoint[1];
        PeerTransfer.Control[] scan = new PeerTransfer.Control[1];
        Runnable search = () -> {
            if (scan[0] != null) scan[0].cancel();
            PeerTransfer.Control control = new PeerTransfer.Control();
            scan[0] = control;
            model.clear();
            status.setText("Пошук одержувачів у локальній мережі…");
            refresh.setEnabled(false);
            new SwingWorker<List<PeerDiscovery.Receiver>, Void>() {
                @Override protected List<PeerDiscovery.Receiver> doInBackground() throws IOException {
                    return PeerDiscovery.find(control);
                }

                @Override protected void done() {
                    if (control.cancelled() || !dialog.isDisplayable()) return;
                    refresh.setEnabled(true);
                    try {
                        List<PeerDiscovery.Receiver> found = get();
                        model.addAll(found);
                        status.setText(found.isEmpty() ? "Одержувача не знайдено. Можна вставити його адресу."
                                : "Виберіть потрібний комп’ютер.");
                        if (found.size() == 1) receivers.setSelectedIndex(0);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } catch (ExecutionException error) {
                        status.setText("Пошук недоступний. Можна вставити адресу одержувача.");
                    }
                }
            }.execute();
        };
        receivers.addListSelectionListener(e -> send.setEnabled(receivers.getSelectedValue() != null));
        send.addActionListener(e -> {
            PeerDiscovery.Receiver picked = receivers.getSelectedValue();
            if (picked == null) return;
            choice[0] = picked.address();
            dialog.dispose();
        });
        manual.addActionListener(e -> {
            String value = appearance.promptText("Підключитися за адресою", "Адреса одержувача",
                    "Вставте рядок, скопійований на приймачі, наприклад 192.168.1.8:53000.", "", "Надіслати");
            if (value == null) return;
            try {
                choice[0] = PeerDiscovery.Endpoint.parse(value);
                dialog.dispose();
            } catch (IllegalArgumentException error) {
                appearance.error(error.getMessage());
            }
        });
        refresh.addActionListener(e -> search.run());
        dialog.addWindowListener(new WindowAdapter() {
            @Override public void windowOpened(WindowEvent e) { search.run(); }
        });
        dialog.pack();
        dialog.setLocationRelativeTo(dialog.getOwner());
        dialog.setVisible(true);
        if (scan[0] != null) scan[0].cancel();
        return choice[0];
    }

    boolean copyReceivingAddress(List<PeerDiscovery.Endpoint> addresses) {
        if (addresses.isEmpty()) return false;
        PeerDiscovery.Endpoint address = addresses.get(0);
        if (addresses.size() > 1) {
            JComboBox<PeerDiscovery.Endpoint> options = new JComboBox<>(addresses.toArray(PeerDiscovery.Endpoint[]::new));
            options.getAccessibleContext().setAccessibleName("Локальна адреса приймача");
            JPanel body = new JPanel(new BorderLayout(0, 8));
            body.setOpaque(false);
            body.add(new JLabel("Виберіть адресу мережі, до якої підключений відправник."), BorderLayout.NORTH);
            body.add(options, BorderLayout.CENTER);
            if (appearance.showOptions("Адреса приймача", body, null, "Копіювати", "Скасувати") != 0) return false;
            address = options.getItemAt(options.getSelectedIndex());
        }
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(address.toString()), null);
            return true;
        } catch (IllegalStateException busy) {
            appearance.showResult(address.toString());
            return false;
        }
    }
}
