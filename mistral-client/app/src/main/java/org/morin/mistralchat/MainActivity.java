package org.morin.mistralchat;
import android.app.Activity;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import android.text.InputType;
import org.json.*;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private EditText key, prompt;
    private Spinner models;
    private TextView transcript,status;
    private ScrollView scroll;
    private Button send,refresh,clear;
    private JSONArray history = new JSONArray();
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        LinearLayout root=new LinearLayout(this); root.setOrientation(1);root.setPadding(dp(14),dp(16),dp(14),dp(10));
        root.setFitsSystemWindows(true);
        TextView title=new TextView(this);title.setText("Mistral Chat");title.setTextSize(24);root.addView(title);
        key=new EditText(this);key.setSingleLine(true);key.setHint("OpenRouter API key");key.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);root.addView(key);
        models=new Spinner(this);root.addView(models);
        refresh=new Button(this);refresh.setText("טען מודלים / Load models");root.addView(refresh);
        status=new TextView(this);status.setText("המפתח נשמר בזיכרון בלבד. בקשות נשלחות ל-OpenRouter ועשויות לעלות כסף.");root.addView(status);
        scroll=new ScrollView(this);transcript=new TextView(this);transcript.setTextSize(16);transcript.setTextIsSelectable(true);transcript.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);scroll.addView(transcript);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        prompt=new EditText(this);prompt.setHint("כתוב הודעה");prompt.setMinLines(2);prompt.setMaxLines(5);prompt.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);root.addView(prompt);
        LinearLayout buttons=new LinearLayout(this);send=new Button(this);send.setText("שלח");clear=new Button(this);clear.setText("שיחה חדשה");buttons.addView(send,new LinearLayout.LayoutParams(0,-2,1));buttons.addView(clear,new LinearLayout.LayoutParams(0,-2,1));root.addView(buttons);setContentView(root);
        send.setEnabled(false);refresh.setOnClickListener(v->loadModels());send.setOnClickListener(v->sendMessage());clear.setOnClickListener(v->{history=new JSONArray();transcript.setText("");status.setText("שיחה חדשה");});
    }
    private String request(String path,String token,JSONObject body)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL("https://openrouter.ai/api/v1/"+path).openConnection();
        c.setConnectTimeout(20000);c.setReadTimeout(90000);c.setRequestProperty("Accept","application/json");
        if(!token.isEmpty())c.setRequestProperty("Authorization","Bearer "+token);
        try{
            if(body!=null){c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");try(OutputStream out=c.getOutputStream()){out.write(body.toString().getBytes(StandardCharsets.UTF_8));}}
            int code=c.getResponseCode();InputStream in=code>=200&&code<300?c.getInputStream():c.getErrorStream();
            if(in==null)throw new IOException("HTTP "+code);
            String response;try(InputStream s=in;ByteArrayOutputStream o=new ByteArrayOutputStream()){byte[] buf=new byte[8192];int n;while((n=s.read(buf))!=-1)o.write(buf,0,n);response=o.toString("UTF-8");}
            if(code<200||code>=300)throw new IOException("HTTP "+code+" "+response.substring(0,Math.min(400,response.length())));
            return response;
        }finally{c.disconnect();}
    }
    private void busy(boolean on){refresh.setEnabled(!on);clear.setEnabled(!on);models.setEnabled(!on);send.setEnabled(!on&&models.getCount()>0);}
    private void loadModels(){String token=key.getText().toString().trim();busy(true);status.setText("טוען מודלים...");
        worker.execute(()->{try{
            JSONArray arr=new JSONObject(request("models",token,null)).getJSONArray("data");
            ArrayList<String> ids=new ArrayList<>();
            for(int i=0;i<arr.length();i++){JSONObject x=arr.getJSONObject(i);String id=x.optString("id");if(id.startsWith("mistralai/"))ids.add(id);}
            Collections.sort(ids);runOnUiThread(()->{ArrayAdapter<String> a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,ids);models.setAdapter(a);status.setText("מודלים זמינים: "+ids.size());busy(false);});
        }catch(Exception ex){runOnUiThread(()->{status.setText("שגיאה: "+ex.getMessage());busy(false);});}});
    }
    private void append(String s){transcript.append(s+"\n\n");scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));}
    private void sendMessage(){String text=prompt.getText().toString().trim(), token=key.getText().toString().trim();Object selected=models.getSelectedItem();if(text.isEmpty()||token.isEmpty()||selected==null){status.setText("יש להזין מפתח, לבחור מודל ולכתוב הודעה");return;}
        String model=selected.toString();busy(true);status.setText("ממתין לתשובה...");
        worker.execute(()->{try{
            JSONArray next=new JSONArray(history.toString());next.put(new JSONObject().put("role","user").put("content",text));
            JSONObject body=new JSONObject().put("model",model).put("messages",next).put("max_tokens",2048);
            JSONObject res=new JSONObject(request("chat/completions",token,body));String reply=res.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content","");
            if(reply.isEmpty())throw new IOException("Empty response");
            next.put(new JSONObject().put("role","assistant").put("content",reply));
            runOnUiThread(()->{history=next;append("אתה: "+text);append("Mistral: "+reply);prompt.setText("");status.setText("מוכן");busy(false);});
        }catch(Exception ex){runOnUiThread(()->{status.setText("שגיאה: "+ex.getMessage());busy(false);});}});
    }
    @Override protected void onDestroy(){worker.shutdownNow();super.onDestroy();}
}
