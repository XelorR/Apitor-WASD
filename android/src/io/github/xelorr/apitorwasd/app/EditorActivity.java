// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.app;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import static io.github.xelorr.apitorwasd.core.Tr.tr;

/**
 * Клавиша e/E: программа текстом — то, что на компьютере открывается
 * во внешнем $EDITOR. Ctrl+S — сохранить, Esc — закрыть без изменений.
 */
public final class EditorActivity extends Activity {
    static boolean open;
    private EditText edit;
    private boolean answered;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        open = true;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF121418);
        int pad = (int) (8 * dp);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText(tr("Программа текстом — Ctrl+S сохранить, Esc закрыть",
                "Program as text — Ctrl+S to save, Esc to close"));
        title.setTextColor(0xFFE8E6EE);
        title.setTextSize(14);
        root.addView(title);
        TextView help = new TextView(this);
        help.setText(tr("«вперёд 5», «вправо 2», «пауза 1», «цвет 3», «мигнуть 2», «вперёд 1.2с», "
                        + "«скорость 8», «повтор 3», # комментарий — по-русски и по-английски",
                "«forward 5», «right 2», «pause 1», «color 3», «blink 2», «forward 1.2s», "
                        + "«speed 8», «repeat 3», # comment — English and Russian"));
        help.setTextColor(0xFF9AA3B2);
        help.setTextSize(11);
        help.setPadding(0, 0, 0, pad);
        root.addView(help);

        edit = new EditText(this);
        edit.setTypeface(Typeface.MONOSPACE);
        edit.setTextColor(0xFFFFFFFF);
        edit.setTextSize(15);
        edit.setGravity(Gravity.TOP | Gravity.START);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setHorizontallyScrolling(false);
        String text = getIntent().getStringExtra("text");
        edit.setText(text == null ? "" : text);
        root.addView(edit, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END);
        Button cancel = new Button(this);
        cancel.setText(tr("Закрыть (Esc)", "Close (Esc)"));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                answer(null);
            }
        });
        Button save = new Button(this);
        save.setText(tr("Сохранить (Ctrl+S)", "Save (Ctrl+S)"));
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                answer(edit.getText().toString());
            }
        });
        buttons.addView(cancel);
        buttons.addView(save);
        root.addView(buttons);
        setContentView(root);
        edit.requestFocus();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            int code = e.getKeyCode();
            if (e.isCtrlPressed() && (code == KeyEvent.KEYCODE_S || code == KeyEvent.KEYCODE_ENTER)) {
                answer(edit.getText().toString());
                return true;
            }
            if (code == KeyEvent.KEYCODE_ESCAPE) {
                answer(null);
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public void onBackPressed() {
        answer(null);
    }

    private void answer(String text) {
        if (answered) return;
        answered = true;
        Session.get(this).remote.externalEditorDone(text);
        finish();
    }

    @Override protected void onDestroy() {
        open = false;
        if (!answered && isFinishing()) {
            answered = true;
            Session.get(this).remote.externalEditorDone(null);
        }
        super.onDestroy();
    }
}
