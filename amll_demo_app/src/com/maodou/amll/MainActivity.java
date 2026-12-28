package com.maodou.amll;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Demo entry: search NetEase Cloud Music, then open the native AMLL lyric player. */
public class MainActivity extends Activity {
    private EditText input;
    private Button searchBtn;
    private ListView list;
    private TextView status;
    private ArrayAdapter<String> adapter;
    private final List<NetEaseApi.Song> results = new ArrayList<NetEaseApi.Song>();
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF101318);
        int pad = dp(16);
        root.setPadding(pad, pad + dp(24), pad, 0);

        TextView title = new TextView(this);
        title.setText("AMLL 逐字歌词演示 · 网易云歌词");
        title.setTextColor(Color.WHITE);
        title.setTextSize(20);
        root.addView(title);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(12), 0, dp(8));

        input = new EditText(this);
        input.setHint("搜索歌曲名 / 歌手");
        input.setHintTextColor(0xFF808080);
        input.setTextColor(Color.WHITE);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(input, lp);

        searchBtn = new Button(this);
        searchBtn.setText("搜索");
        row.addView(searchBtn);
        root.addView(row);

        status = new TextView(this);
        status.setTextColor(0xFFAAAAAA);
        status.setTextSize(12);
        status.setPadding(0, 0, 0, dp(8));
        root.addView(status);

        list = new ListView(this);
        list.setBackgroundColor(0xFF101318);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, new ArrayList<String>()) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(position == 0 ? Color.WHITE : Color.rgb(220, 220, 220));
                tv.setTextSize(16);
                tv.setPadding(dp(4), dp(10), dp(4), dp(10));
                return tv;
            }
        };
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        searchBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doSearch(); }
        });
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= results.size()) return;
                NetEaseApi.Song song = results.get(position);
                Intent it = new Intent(MainActivity.this, LyricPlayerActivity.class);
                it.putExtra("id", song.id);
                it.putExtra("name", song.name);
                it.putExtra("artist", song.artist);
                it.putExtra("duration", song.durationMs);
                it.putExtra("cover", song.coverUrl);
                startActivity(it);
            }
        });

        setContentView(root);

        // Demo opens directly with a known song that has word-by-word (YRC) lyrics.
        input.setText("孤勇者");
        doSearch();
    }

    private void doSearch() {
        final String kw = input.getText().toString().trim();
        if (kw.length() == 0) return;
        status.setText("搜索中…");
        results.clear();
        adapter.clear();
        adapter.notifyDataSetChanged();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final List<NetEaseApi.Song> list = NetEaseApi.search(kw, 20);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            results.clear();
                            results.addAll(list);
                            adapter.clear();
                            for (NetEaseApi.Song s : list) adapter.add(s.name + "\n" + s.artist + " · " + s.album);
                            adapter.notifyDataSetChanged();
                            status.setText("共 " + list.size() + " 条结果，点击进入播放器");
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            status.setText("搜索失败: " + e);
                            Toast.makeText(MainActivity.this, "搜索失败: " + e, Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }).start();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
}
