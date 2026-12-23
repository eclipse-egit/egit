/*******************************************************************************
 * Copyright (C) 2026 Lars Vogel <Lars.Vogel@vogella.com> and others
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.egit.ui.internal.components;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.forms.FormColors;

/**
 * {@link FormColors} whose border color follows a theme switch.
 */
public class ThemeFormColors extends FormColors {

	/**
	 * Creates new {@link ThemeFormColors}.
	 *
	 * @param display
	 *            to create the colors for
	 */
	public ThemeFormColors(Display display) {
		super(display);
	}

	@Override
	public Color getBorderColor() {
		Color current = getDisplay().getSystemColor(SWT.COLOR_LIST_BACKGROUND);
		if (!current.equals(getBackground())) {
			initialize();
		}
		return super.getBorderColor();
	}
}
