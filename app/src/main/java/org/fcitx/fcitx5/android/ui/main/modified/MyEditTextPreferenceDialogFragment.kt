/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.modified

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.preference.EditTextPreference
import androidx.preference.EditTextPreferenceDialogFragmentCompat
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.main.settings.EditTextIntPreference

class MyEditTextPreferenceDialogFragment : EditTextPreferenceDialogFragmentCompat() {

    /** The dialog's only text field, captured while binding its content view. */
    private var editText: EditText? = null

    override fun onCreateDialog(savedInstanceState: Bundle?) =
        materialDialog(::onCreateDialogView, ::onBindDialogView, ::onPrepareDialogBuilder).also { dialog ->
            dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            val pref = preference
            if (pref is EditTextIntPreference) {
                // The stock positive button dismisses the dialog before the preference can
                // reject the value, so an empty or out-of-range number closed the dialog and
                // silently changed nothing. Validate first and keep the dialog open.
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val edit = editText
                        val value = edit?.text?.toString().orEmpty()
                        if (!pref.acceptsText(value)) {
                            edit?.error = getString(R.string.invalid_value)
                            return@setOnClickListener
                        }
                        if (pref.callChangeListener(value)) {
                            pref.text = value
                        }
                        dialog.dismiss()
                    }
                }
            }
        }

    override fun onPrepareDialogBuilder(builder: AlertDialog.Builder) {
        val p = preference as EditTextPreference
        if (p.hasDefaultValue()) {
            builder.setNeutralButton(R.string.default_) { _, _ ->
                p.restore()
            }
        }
        super.onPrepareDialogBuilder(builder)
    }

    override fun onBindDialogView(view: View) {
        super.onBindDialogView(view)
        fixDialogMargin(view)
        editText = view.firstEditText()
    }

    private fun View.firstEditText(): EditText? {
        if (this is EditText) return this
        if (this is ViewGroup) {
            for (index in 0 until childCount) {
                getChildAt(index).firstEditText()?.let { return it }
            }
        }
        return null
    }

    companion object {
        fun newInstance(key: String): MyEditTextPreferenceDialogFragment {
            val fragment = MyEditTextPreferenceDialogFragment()
            val b = Bundle(1)
            b.putString(ARG_KEY, key)
            fragment.arguments = b
            return fragment
        }
    }
}
