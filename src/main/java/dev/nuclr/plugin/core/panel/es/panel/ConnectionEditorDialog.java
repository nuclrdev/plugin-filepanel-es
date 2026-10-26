/*

	Copyright 2026 Sergio, Nuclr (https://nuclr.dev)

	Licensed under the Apache License, Version 2.0 (the "License");
	you may not use this file except in compliance with the License.
	You may obtain a copy of the License at

	http://www.apache.org/licenses/LICENSE-2.0

	Unless required by applicable law or agreed to in writing, software
	distributed under the License is distributed on an "AS IS" BASIS,
	WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
	See the License for the specific language governing permissions and
	limitations under the License.

*/
package dev.nuclr.plugin.core.panel.es.panel;

import static dev.nuclr.plugin.core.panel.es.Messages.tr;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.util.Locale;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;

import dev.nuclr.plugin.core.panel.es.connection.AuthType;
import dev.nuclr.plugin.core.panel.es.connection.EsConnectionProfile;

/** F7 "New Connection..." / F4 "Edit Connection..." form. */
public final class ConnectionEditorDialog extends JDialog {

	private static final long serialVersionUID = 1L;

	/**
	 * @param secret what was typed, or {@code null} when the box was left blank (on an
	 *               edit: keep the stored secret)
	 */
	public record Result(EsConnectionProfile profile, String secret, boolean rememberSecret) {
	}

	/** Tries a connection without saving it; returns the text to show, or throws with the failure. */
	@FunctionalInterface
	public interface Tester {
		String test(EsConnectionProfile profile, String secret) throws Exception;
	}

	private final JTextField nameField = new JTextField(28);
	private final JTextField urlField = new JTextField(28);
	private final JComboBox<AuthType> authCombo = new JComboBox<>(AuthType.values());
	private final JTextField usernameField = new JTextField(18);
	private final JLabel secretLabel = new JLabel();
	private final JPasswordField secretField = new JPasswordField(18);
	private final JCheckBox rememberBox = new JCheckBox(tr("secret.remember"), true);
	private final JTextField caField = new JTextField(22);
	private final JButton browseCaButton = new JButton(tr("editor.browse"));
	private final JCheckBox trustAllBox = new JCheckBox(tr("editor.trust.all"));
	private final JTextArea statusArea = new JTextArea(3, 1);
	private final JButton testButton = new JButton(tr("editor.test"));

	private final Tester tester;
	private String idBeingEdited;
	private Result result;

	private ConnectionEditorDialog(Window owner, String title, Tester tester) {
		super(owner, title, ModalityType.APPLICATION_MODAL);
		this.tester = tester;
		buildUi();
	}

	public static Result showNew(Window owner, Tester tester) {
		var dialog = new ConnectionEditorDialog(owner, tr("editor.title.new"), tester);
		dialog.urlField.setText("http://localhost:9200");
		dialog.onAuthChanged();
		dialog.setVisible(true);
		return dialog.result;
	}

	public static Result showEdit(Window owner, EsConnectionProfile existing, boolean hasStoredSecret, Tester tester) {
		var dialog = new ConnectionEditorDialog(owner, tr("editor.title.edit"), tester);
		dialog.populateFrom(existing, hasStoredSecret);
		dialog.setVisible(true);
		return dialog.result;
	}

	private void populateFrom(EsConnectionProfile p, boolean hasStoredSecret) {
		idBeingEdited = p.getId();
		nameField.setText(p.getName());
		urlField.setText(p.getUrl());
		authCombo.setSelectedItem(p.getAuthType() == null ? AuthType.NONE : p.getAuthType());
		usernameField.setText(p.getUsername());
		caField.setText(p.getCaCertPath());
		trustAllBox.setSelected(p.isTrustAllCertificates());
		rememberBox.setSelected(hasStoredSecret || !p.needsSecret());
		if (hasStoredSecret) {
			secretField.setToolTipText(tr("editor.secret.keep.tooltip"));
		}
		onAuthChanged();
	}

	private void buildUi() {
		authCombo.setRenderer(new DefaultListCellRenderer() {
			private static final long serialVersionUID = 1L;

			@Override
			public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected,
					boolean focus) {
				Object label = value instanceof AuthType type ? tr("auth." + type.name().toLowerCase(Locale.ROOT)) : value;
				return super.getListCellRendererComponent(list, label, index, selected, focus);
			}
		});
		authCombo.addActionListener(e -> onAuthChanged());
		browseCaButton.addActionListener(e -> browseCa());
		testButton.addActionListener(e -> runTest());

		nameField.setToolTipText(tr("editor.name.tooltip"));
		urlField.setToolTipText(tr("editor.url.tooltip"));
		caField.setToolTipText(tr("editor.ca.tooltip"));
		trustAllBox.setToolTipText(tr("editor.trust.all.tooltip"));

		var form = new JPanel(new GridBagLayout());
		form.setBorder(BorderFactory.createEmptyBorder(10, 10, 4, 10));
		int row = 0;
		row = addRow(form, row, new JLabel(tr("editor.name")), nameField);
		row = addRow(form, row, new JLabel(tr("editor.url")), urlField);
		row = addRow(form, row, new JLabel(tr("editor.auth")), authCombo);
		row = addRow(form, row, new JLabel(tr("editor.username")), usernameField);
		row = addRow(form, row, secretLabel, secretField);
		row = addRow(form, row, null, rememberBox);
		var caRow = new JPanel(new BorderLayout(4, 0));
		caRow.add(caField, BorderLayout.CENTER);
		caRow.add(browseCaButton, BorderLayout.EAST);
		row = addRow(form, row, new JLabel(tr("editor.ca")), caRow);
		row = addRow(form, row, null, trustAllBox);

		statusArea.setEditable(false);
		statusArea.setLineWrap(true);
		statusArea.setWrapStyleWord(true);
		statusArea.setOpaque(false);
		var statusScroll = new JScrollPane(statusArea, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
				ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
		statusScroll.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));

		var ok = new JButton(tr("common.ok"));
		var cancel = new JButton(tr("common.cancel"));
		ok.addActionListener(e -> onOk());
		cancel.addActionListener(e -> dispose());
		var buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
		buttons.add(testButton);
		buttons.add(ok);
		buttons.add(cancel);

		var south = new JPanel(new BorderLayout());
		south.add(statusScroll, BorderLayout.CENTER);
		south.add(buttons, BorderLayout.SOUTH);

		getContentPane().setLayout(new BorderLayout());
		getContentPane().add(form, BorderLayout.CENTER);
		getContentPane().add(south, BorderLayout.SOUTH);
		getRootPane().setDefaultButton(ok);
		getRootPane().registerKeyboardAction(e -> dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
				JComponent.WHEN_IN_FOCUSED_WINDOW);
		setDefaultCloseOperation(DISPOSE_ON_CLOSE);
		pack();
		setResizable(false);
		setLocationRelativeTo(getOwner());
	}

	private static int addRow(JPanel form, int row, JLabel label, JComponent field) {
		var c = new GridBagConstraints();
		c.gridy = row;
		c.insets = new Insets(3, 3, 3, 3);
		c.anchor = GridBagConstraints.WEST;
		if (label != null) {
			c.gridx = 0;
			form.add(label, c);
		}
		c.gridx = 1;
		c.fill = GridBagConstraints.HORIZONTAL;
		c.weightx = 1;
		form.add(field, c);
		return row + 1;
	}

	private void onAuthChanged() {
		AuthType type = (AuthType) authCombo.getSelectedItem();
		usernameField.setEnabled(type == AuthType.BASIC);
		boolean secret = type != null && type.needsSecret();
		secretField.setEnabled(secret);
		rememberBox.setEnabled(secret);
		secretLabel.setText(switch (type == null ? AuthType.NONE : type) {
			case API_KEY -> tr("editor.secret.api.key");
			case BEARER -> tr("editor.secret.token");
			default -> tr("editor.secret.password");
		});
	}

	private void browseCa() {
		var chooser = new JFileChooser();
		chooser.setDialogTitle(tr("editor.ca"));
		if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
			caField.setText(chooser.getSelectedFile().getAbsolutePath());
		}
	}

	private EsConnectionProfile profileFromForm() {
		AuthType type = (AuthType) authCombo.getSelectedItem();
		return EsConnectionProfile.builder()
				.id(idBeingEdited)
				.name(nameField.getText().trim())
				.url(urlField.getText().trim())
				.authType(type == null ? AuthType.NONE : type)
				.username(blankToNull(usernameField.getText()))
				.caCertPath(blankToNull(caField.getText()))
				.trustAllCertificates(trustAllBox.isSelected())
				.build();
	}

	private String typedSecret() {
		String typed = new String(secretField.getPassword());
		return typed.isBlank() ? null : typed;
	}

	private String validateForm() {
		if (nameField.getText().isBlank()) {
			return tr("editor.error.name");
		}
		if (urlField.getText().isBlank()) {
			return tr("editor.error.url");
		}
		return null;
	}

	private void runTest() {
		String problem = validateForm();
		if (problem != null) {
			statusArea.setText(problem);
			return;
		}
		EsConnectionProfile profile = profileFromForm();
		String secret = typedSecret();
		testButton.setEnabled(false);
		statusArea.setText(tr("editor.testing"));
		Thread.ofVirtual().name("es-test-connection").start(() -> {
			String text;
			try {
				text = tester.test(profile, secret);
			} catch (Exception e) {
				text = tr("editor.test.failed", e.getMessage());
			}
			String shown = text;
			SwingUtilities.invokeLater(() -> {
				statusArea.setText(shown);
				statusArea.setCaretPosition(0);
				testButton.setEnabled(true);
			});
		});
	}

	private void onOk() {
		String problem = validateForm();
		if (problem != null) {
			statusArea.setText(problem);
			return;
		}
		EsConnectionProfile profile = profileFromForm();
		result = new Result(profile, profile.needsSecret() ? typedSecret() : null,
				profile.needsSecret() && rememberBox.isSelected());
		dispose();
	}

	private static String blankToNull(String text) {
		return text == null || text.isBlank() ? null : text.trim();
	}
}
