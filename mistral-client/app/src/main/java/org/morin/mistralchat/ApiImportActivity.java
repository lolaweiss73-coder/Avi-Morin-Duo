package org.morin.mistralchat;

import android.app.Activity;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.text.InputType;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public class ApiImportActivity extends Activity {
    private EditText endpoint, rowsPath, nextPath, startPage, step, maxPages, headerName, headerValue, method, body, format;
    private TextView status;
    private Button start,stop,export;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private volatile boolean cancelled=false;
    private volatile HttpURLConnection active;
    private long lastJob=-1;
    private boolean running=false;
    private static final int EXPORT=701;
    private static final int MAX_RESPONSE=8*1024*1024;
    private static final long MAX_TOTAL=128L*1024*1024;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        ScrollView scroll=new ScrollView(this);
        LinearLayout root=new LinearLayout(this);root.setOrientation(1);root.setPadding(18,18,18,18);scroll.addView(root);setContentView(scroll);
        TextView title=new TextView(this);title.setText("ייבוא REST API");title.setTextSize(24);root.addView(title);
        TextView help=new TextView(this);help.setText("הזן כתובת API מורשית לפי התיעוד. ייבוא אוטומטי של דפים ושמירה מקומית. מפתח המקור נשאר במכשיר ואינו נשלח למודל. תמיכה ב-JSON, CSV, XML ו-RSS וב-GET או POST לקריאה בלבד. הכתובת חייבת להיות HTTPS.");root.addView(help);
        endpoint=field(root,"כתובת HTTPS; אפשר להשתמש ב-{page} או {offset}",getIntent().getStringExtra("endpoint"));
        format=field(root,"פורמט: JSON / CSV / XML / RSS",getIntent().getStringExtra("format") == null ? "JSON" : getIntent().getStringExtra("format"));
        method=field(root,"HTTP method (GET / POST)","GET");
        body=field(root,"גוף JSON אופציונלי ל-POST; אפשר {page} או {offset}","");
        rowsPath=field(root,"נתיב JSON או שם תגית XML (ברירת מחדל: item או record)",getIntent().getStringExtra("rows"));
        nextPath=field(root,"נתיב JSON לקישור הדף הבא, למשל links.next; אופציונלי",getIntent().getStringExtra("next"));
        startPage=field(root,"מספר דף או offset התחלתי","1");
        step=field(root,"תוספת בכל דף (1 לדף, גודל דף ל-offset)","1");
        maxPages=field(root,"מקסימום דפים (1–1000)","100");
        headerName=field(root,"שם כותרת אימות אופציונלית, למשל Authorization","");
        headerValue=field(root,"ערך כותרת אימות; לדוגמה Bearer …","");
        headerValue.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);headerValue.setSaveEnabled(false);
        endpoint.setSaveEnabled(false);body.setSaveEnabled(false);
        status=new TextView(this);status.setText("מוכן");status.setTextIsSelectable(true);root.addView(status);
        start=new Button(this);start.setText("התחל ייבוא");root.addView(start);
        stop=new Button(this);stop.setText("עצור ושמור");stop.setEnabled(false);root.addView(stop);
        export=new Button(this);export.setText("ייצוא רשומות אחרונות ל-JSONL");root.addView(export);
        start.setOnClickListener(v->begin());stop.setOnClickListener(v->{cancelled=true;HttpURLConnection c=active;if(c!=null)c.disconnect();status.setText("עוצר...");});
        export.setOnClickListener(v->pickExport());
        worker.execute(()->{try(SQLiteDatabase db=database();Cursor c=db.rawQuery("SELECT max(id) FROM imports",null)){if(c.moveToFirst()&&!c.isNull(0)){long id=c.getLong(0);runOnUiThread(()->{if(lastJob<0)lastJob=id;});}}catch(Exception ignored){}});
    }
    private EditText field(LinearLayout parent,String label,String initial){
        TextView t=new TextView(this);t.setText(label);parent.addView(t);
        EditText e=new EditText(this);e.setText(initial);e.setTextSize(14);e.setSingleLine(false);e.setMaxLines(4);parent.addView(e);return e;
    }
    private String val(EditText e){return e.getText().toString().trim();}
    private SQLiteDatabase database(){
        SQLiteDatabase db=openOrCreateDatabase("api_imports.db",MODE_PRIVATE,null);
        db.execSQL("CREATE TABLE IF NOT EXISTS imports(id INTEGER PRIMARY KEY AUTOINCREMENT, origin TEXT NOT NULL, state TEXT NOT NULL, pages INTEGER DEFAULT 0, records INTEGER DEFAULT 0, created INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS records(job INTEGER NOT NULL, seq INTEGER PRIMARY KEY AUTOINCREMENT, payload TEXT NOT NULL, UNIQUE(job,payload))");
        return db;
    }
    private static String expand(String value,long p){return value.replace("{page}",Long.toString(p)).replace("{offset}",Long.toString(p));}
    static URL validate(String value)throws Exception{
        URL url=new URL(value);
        if(!url.getProtocol().equals("https")||url.getUserInfo()!=null||url.getHost().isEmpty()||url.getRef()!=null)throw new IOException("HTTPS URL required");
        int port=url.getPort();if(port!=-1&&port!=443)throw new IOException("Only HTTPS port 443 supported");
        for(InetAddress a:InetAddress.getAllByName(url.getHost())){
            byte[] b=a.getAddress();
            boolean local=a.isAnyLocalAddress()||a.isLoopbackAddress()||a.isLinkLocalAddress()||a.isSiteLocalAddress()||a.isMulticastAddress();
            if(b.length==4){int first=b[0]&255,second=b[1]&255;local|=first==0||first>=224||(first==100&&second>=64&&second<=127);}
            if(b.length==16)local|=(b[0]&254)==252;
            if(local)throw new IOException("Private or local addresses are not permitted");
        }
        return url;
    }
    private static String origin(URL url){return url.getProtocol()+"://"+url.getHost().toLowerCase(Locale.ROOT);}
    private static Object at(Object root,String path)throws JSONException{
        if(path.isEmpty()||path.equals("$"))return root;
        if(path.startsWith("$."))path=path.substring(2);
        Object o=root;
        for(String part:path.split("\\.")){
            if(o instanceof JSONObject){o=((JSONObject)o).opt(part);}
            else if(o instanceof JSONArray){try{o=((JSONArray)o).opt(Integer.parseInt(part));}catch(NumberFormatException ex){return null;}}
            else return null;
            if(o==null||o==JSONObject.NULL)return null;
        }return o;
    }
    private String read(URL url,String method,String body,String name,String value,String kind)throws Exception{
        HttpURLConnection c=(HttpURLConnection)url.openConnection();active=c;
        c.setInstanceFollowRedirects(false);c.setConnectTimeout(15000);c.setReadTimeout(30000);
        c.setRequestMethod(method);c.setRequestProperty("Accept", kind.equals("CSV") ? "text/csv" : kind.equals("JSON") ? "application/json" : "application/xml, application/rss+xml, text/xml");c.setRequestProperty("User-Agent","MistralResearch/1.5");
        if(!name.isEmpty())c.setRequestProperty(name,value);
        try{
            if(method.equals("POST")){c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");try(OutputStream out=c.getOutputStream()){out.write(body.getBytes(StandardCharsets.UTF_8));}}
            int code=c.getResponseCode();
            if(code==429||code==503)throw new IOException("HTTP "+code+"; rate limit or temporary outage. Partial data retained.");
            if(code<200||code>=300)throw new IOException("HTTP "+code+"; redirects not followed.");
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buf=new byte[8192];int n,total=0;
                while((n=in.read(buf))!=-1){if(cancelled)throw new InterruptedIOException("Cancelled");total+=n;if(total>MAX_RESPONSE)throw new IOException("Response exceeds 8 MiB");out.write(buf,0,n);}
                return out.toString("UTF-8");
            }
        }finally{active=null;c.disconnect();}
    }
    private void begin(){
        final String u=val(endpoint),m=val(method).toUpperCase(Locale.ROOT),payload=val(body),rp=val(rowsPath),np=val(nextPath),hn=val(headerName),hv=val(headerValue);
        final String kind=val(format).toUpperCase(Locale.ROOT);
        final long p,delta;final int limit;
        try{
            if (!Arrays.asList("JSON","CSV","XML","RSS").contains(kind) || (!kind.equals("JSON") && !np.isEmpty())) throw new IllegalArgumentException();
            p=Long.parseLong(val(startPage));delta=Long.parseLong(val(step));limit=Integer.parseInt(val(maxPages));
            if(p<0||p>1000000000L||delta<1||delta>1000000||limit<1||limit>1000||!u.startsWith("https://"))throw new IllegalArgumentException();
            if(!m.equals("GET")&&!m.equals("POST"))throw new IllegalArgumentException();
            if(!hn.isEmpty()&&(!hn.matches("[A-Za-z0-9-]{1,100}")||hn.matches("(?i)host|connection|content-length|transfer-encoding|cookie|proxy-.*")))throw new IllegalArgumentException();
            if(hv.contains("\r")||hv.contains("\n")||(!hv.isEmpty()&&hn.isEmpty()))throw new IllegalArgumentException();
            if(m.equals("POST"))new JSONTokener(expand(payload,p)).nextValue();
        }catch(Exception e){status.setText("הגדרות לא תקינות. בדוק כתובת, אימות ומספרי דפים.");return;}
        new android.app.AlertDialog.Builder(this).setTitle("אישור ייבוא")
            .setMessage("הייבוא יפנה לכתובת שהזנת, עד "+limit+" דפים. עליך לוודא הרשאה ושימוש לקריאה בלבד. נשמרים עד 128 MiB בכל משימה.")
            .setNegativeButton("ביטול",null).setPositiveButton("ייבא",(d,w)->runImport(u,m,payload,rp,np,hn,hv,p,delta,limit,kind)).show();
    }
    private void busy(boolean b){running=b;start.setEnabled(!b);stop.setEnabled(b);export.setEnabled(!b);}
    private void runImport(String template,String method,String body,String rows,String next,String hn,String hv,long page,long delta,int limit,String kind){
        cancelled=false;busy(true);status.setText("מתחיל...");
        worker.execute(()->{
            long currentPage=page,job=-1,totalBytes=0,count=0;int pages=0;String finalState="complete",detail="";
            try(SQLiteDatabase db=database()){
                URL first=validate(expand(template,currentPage));String approved=origin(first);
                ContentValues init=new ContentValues();init.put("origin",approved);init.put("state","running");init.put("created",System.currentTimeMillis());job=db.insertOrThrow("imports",null,init);
                URL current=first;Set<String> seen=new HashSet<>();
                boolean templated=template.contains("{page}")||template.contains("{offset}")||body.contains("{page}")||body.contains("{offset}");
                while(!cancelled&&pages<limit){
                    URL url=validate(current.toExternalForm());
                    if(!origin(url).equals(approved))throw new IOException("Next page outside approved origin");
                    String requestBody=expand(body,currentPage);
                    if(!seen.add(url.toExternalForm()+"\n"+requestBody))throw new IOException("Repeated page");
                    String raw=read(url,method,requestBody,hn,hv,kind);
                    totalBytes+=raw.getBytes(StandardCharsets.UTF_8).length;
                    if(totalBytes>MAX_TOTAL)throw new IOException("128 MiB limit reached");
                    Object root = null;
                    JSONArray array;
                    switch (kind) {
                        case "CSV": array = TabularRecords.csv(raw); break;
                        case "XML":
                        case "RSS":
                            array = TabularRecords.xml(raw, rows.isEmpty() ? (kind.equals("RSS") ? "item" : "record") : rows);
                            break;
                        default:
                            root = new JSONTokener(raw).nextValue();
                            Object found = at(root, rows);
                            if (found instanceof JSONArray) array = (JSONArray) found;
                            else if (found instanceof JSONObject) array = new JSONArray().put(found);
                            else throw new IOException("Expected JSON object or array at the records path");
                    }
                    if(array.length()==0)break;
                    long added=0;
                    db.beginTransaction();
                    try{for(int i=0;i<array.length();i++){
                        ContentValues record=new ContentValues();record.put("job",job);String encoded=new JSONArray().put(array.get(i)).toString();record.put("payload",encoded.substring(1,encoded.length()-1));
                        if(db.insertWithOnConflict("records",null,record,SQLiteDatabase.CONFLICT_IGNORE)!=-1)added++;
                    }db.setTransactionSuccessful();}finally{db.endTransaction();}
                    count+=added;pages++;
                    ContentValues progress=new ContentValues();progress.put("pages",pages);progress.put("records",count);db.update("imports",progress,"id=?",new String[]{Long.toString(job)});
                    final int shownPages=pages;final long shownCount=count;
                    runOnUiThread(()->status.setText("דפים: "+shownPages+" | רשומות ייחודיות: "+shownCount));
                    Object link=next.isEmpty()?null:at(root,next);
                    if(link instanceof String&&!((String)link).trim().isEmpty()){
                        current=new URL(url,(String)link);
                        if(!origin(current).equals(approved))throw new IOException("Next link outside approved origin");
                        currentPage+=delta;
                    }else if(!next.isEmpty()||!templated)break;
                    else{currentPage+=delta;current=new URL(expand(template,currentPage));}
                    if(pages>=limit){finalState="limit";detail="הגעת למגבלת דפים";break;}
                    Thread.sleep(350);
                }
                if(cancelled){finalState="cancelled";detail="הופסק בידי המשתמש";}
                ContentValues done=new ContentValues();done.put("state",finalState);done.put("pages",pages);done.put("records",count);db.update("imports",done,"id=?",new String[]{Long.toString(job)});
            }catch(Exception e){
                finalState=cancelled?"cancelled":"partial";detail=cancelled?"הופסק":String.valueOf(e.getMessage());
                if(job>=0)try(SQLiteDatabase db=database()){ContentValues done=new ContentValues();done.put("state",finalState);db.update("imports",done,"id=?",new String[]{Long.toString(job)});}catch(Exception ignored){}
            }
            final long id=job,n=count;final int pg=pages;final String result=finalState,why=detail;
            runOnUiThread(()->{if(id>=0)lastJob=id;status.setText("מצב: "+result+" | דפים: "+pg+" | רשומות: "+n+"\n"+why);busy(false);});
        });
    }
    private void pickExport(){
        if(lastJob<0){status.setText("אין עדיין ייבוא לייצוא");return;}
        Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.setType("application/x-ndjson");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_TITLE,"api-import-"+lastJob+".jsonl");startActivityForResult(i,EXPORT);
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(request!=EXPORT||result!=RESULT_OK||data==null||data.getData()==null)return;
        final long job=lastJob;busy(true);stop.setEnabled(false);
        worker.execute(()->{try(SQLiteDatabase db=database();Cursor c=db.rawQuery("SELECT payload FROM records WHERE job=? ORDER BY seq",new String[]{Long.toString(job)})){
            OutputStream os=getContentResolver().openOutputStream(data.getData(),"wt");if(os==null)throw new IOException("Cannot write file");
            try(BufferedWriter out=new BufferedWriter(new OutputStreamWriter(os,StandardCharsets.UTF_8))){while(c.moveToNext()){out.write(c.getString(0));out.newLine();}}
            runOnUiThread(()->{status.setText("הייצוא הסתיים");busy(false);});
        }catch(Exception e){runOnUiThread(()->{status.setText("שגיאה: "+e.getMessage());busy(false);});}});
    }
    @Override protected void onDestroy(){cancelled=true;HttpURLConnection c=active;if(c!=null)c.disconnect();worker.shutdownNow();super.onDestroy();}
}
