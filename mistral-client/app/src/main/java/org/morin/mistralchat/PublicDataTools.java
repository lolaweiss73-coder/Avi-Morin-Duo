package org.morin.mistralchat;

import android.content.Context;
import android.content.ContentValues;
import android.database.sqlite.SQLiteDatabase;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class PublicDataTools {
    private final Context context;
    private final ResearchNetwork network;
    private final boolean downloadsAllowed;
    JSONObject importProposal;
    PublicDataTools(Context context, boolean downloadsAllowed, ResearchNetwork.Progress progress) {
        this.context = context.getApplicationContext();
        this.network = new ResearchNetwork(context, progress);
        this.downloadsAllowed = downloadsAllowed;
    }
    static JSONArray definitions() throws JSONException {
        JSONArray a=new JSONArray();
        a.put(tool("papers","Find scholarly publication metadata in Crossref. Returns DOI, title, publisher and date.",new JSONObject().put("query",prop("string","Research keywords")),new JSONArray().put("query")));
        a.put(tool("world_bank","Retrieve annual official World Bank indicator data. Example indicator SP.POP.TOTL, country ISR.",new JSONObject().put("country",prop("string","ISO country code")).put("indicator",prop("string","World Bank indicator code")).put("start",prop("integer","First year")).put("end",prop("integer","Last year")),new JSONArray().put("country").put("indicator").put("start").put("end")));
        a.put(tool("dataset_search","Discover public research datasets in DataCite. Returns bibliographic metadata and DOI.",new JSONObject().put("query",prop("string","Research dataset keywords")),new JSONArray().put("query")));
        JSONObject keywords = new JSONObject().put("query", prop("string", "Search keywords"));
        JSONObject address = new JSONObject().put("url", prop("string", "Public HTTPS URL"));
        a.put(tool("web_search", "Search for public sources and API documentation", keywords, new JSONArray().put("query")));
        a.put(tool("podcast_search", "Discover publisher RSS feeds by podcast title. Search by title alone first, in its original language.", keywords, new JSONArray().put("query")));
        a.put(tool("read_source", "Preview a public HTTPS page, documentation or JSON, CSV, XML and RSS response", address, new JSONArray().put("url")));
        a.put(tool("download_podcast", "Download all available MP3 enclosures from a publisher feed returned by podcast_search, if requested", address, new JSONArray().put("url")));
        a.put(tool("download_file", "Download a public HTTPS file the user requested and is allowed to save", new JSONObject(address.toString())
            .put("title", prop("string", "Local file title")).put("extension", prop("string", "Extension including dot, for example .csv")),
            new JSONArray().put("url").put("title").put("extension")));
        a.put(tool("prepare_api_import", "Prepare a user-reviewable API import from documented endpoints. Never request credentials in chat. The user can enter an authentication header locally.", new JSONObject(address.toString())
            .put("format", prop("string", "JSON, CSV, XML or RSS")).put("rows", prop("string", "JSON records path or XML record tag"))
            .put("next", prop("string", "Optional JSON path to next-page URL")), new JSONArray().put("url").put("format")));
        return a;
    }
    private static JSONObject prop(String type,String desc)throws JSONException{return new JSONObject().put("type",type).put("description",desc);}
    private static JSONObject tool(String name,String desc,JSONObject properties,JSONArray required)throws JSONException {
        return new JSONObject().put("type","function").put("function",new JSONObject().put("name",name).put("description",desc)
           .put("parameters",new JSONObject().put("type","object").put("properties",properties).put("required",required)));
    }
    private static String query(JSONObject args)throws Exception{
        String q=args.getString("query").trim();
        if(q.isEmpty()||q.length()>300)throw new IOException("Invalid query");
        return URLEncoder.encode(q,"UTF-8");
    }
    private static String get(String url)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);c.setConnectTimeout(12000);c.setReadTimeout(20000);
        c.setRequestProperty("Accept","application/json");c.setRequestProperty("User-Agent","MistralResearch/1.3");
        try{
            int status=c.getResponseCode();
            if(status!=200)throw new IOException("HTTP "+status);
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] b=new byte[8192];int n,total=0;
                while((n=in.read(b))!=-1){total+=n;if(total>2097152)throw new IOException("Response too large");out.write(b,0,n);}
                return out.toString("UTF-8");
            }
        }finally{c.disconnect();}
    }
    JSONObject execute(String name,JSONObject args)throws Exception {
        String source; JSONArray rows=new JSONArray();
        switch(name){
            case "prepare_api_import":
                String endpoint = args.getString("url");
                ApiImportActivity.validate(endpoint.replace("{page}", "1").replace("{offset}", "0"));
                String format = args.getString("format").toUpperCase(Locale.ROOT);
                if (!Arrays.asList("JSON", "CSV", "XML", "RSS").contains(format)) throw new IOException("Unsupported format");
                importProposal = new JSONObject().put("endpoint", endpoint).put("format", format)
                    .put("rows", args.optString("rows")).put("next", args.optString("next"));
                return new JSONObject().put("status", "Prepared for local user review; no import has run");
            case "web_search": return network.webSearch(args.getString("query"));
            case "podcast_search": return network.findPodcasts(args.getString("query"));
            case "read_source": return network.preview(args.getString("url"));
            case "download_podcast":
                if (!downloadsAllowed) throw new IOException("Download permission required for this task");
                return network.downloadPodcast(args.getString("url"));
            case "download_file":
                if (!downloadsAllowed) throw new IOException("Download permission required for this task");
                return network.download(args.getString("url"), args.getString("title"), args.getString("extension"), false);
            case "papers":{
                source="https://api.crossref.org/works?rows=8&select=DOI,title,published,publisher&query.bibliographic="+query(args);
                JSONArray items=new JSONObject(get(source)).getJSONObject("message").getJSONArray("items");
                for(int i=0;i<items.length();i++){
                    JSONObject w=items.getJSONObject(i);
                    JSONArray t=w.optJSONArray("title");
                    rows.put(new JSONObject().put("doi",w.optString("DOI")).put("title",t==null?"":t.optString(0)).put("publisher",w.optString("publisher")).put("published",w.opt("published")));
                }break;
            }
            case "dataset_search":{
                source="https://api.datacite.org/dois?page%5Bsize%5D=8&query="+query(args);
                JSONArray items=new JSONObject(get(source)).getJSONArray("data");
                for(int i=0;i<items.length();i++){
                    JSONObject w=items.getJSONObject(i).getJSONObject("attributes");
                    JSONArray t=w.optJSONArray("titles");JSONObject first=t==null?null:t.optJSONObject(0);
                    rows.put(new JSONObject().put("doi",w.optString("doi")).put("title",first==null?"":first.optString("title")).put("publisher",w.optString("publisher")).put("year",w.opt("publicationYear")));
                }break;
            }
            case "world_bank":{
                String country=args.getString("country").toUpperCase(Locale.ROOT),indicator=args.getString("indicator").toUpperCase(Locale.ROOT);
                int start=args.getInt("start"),end=args.getInt("end");
                if(!country.matches("[A-Z]{2,3}")||!indicator.matches("[A-Z0-9.]{1,50}")||start<1960||end>2100||start>end||end-start>70)throw new IOException("Invalid indicator parameters");
                source="https://api.worldbank.org/v2/country/"+country+"/indicator/"+indicator+"?format=json&per_page=100&date="+start+":"+end;
                JSONArray response=new JSONArray(get(source));JSONArray items=response.optJSONArray(1);
                if(items==null)throw new IOException("Indicator unavailable");
                for(int i=0;i<items.length();i++){
                    JSONObject w=items.getJSONObject(i);rows.put(new JSONObject().put("year",w.optString("date")).put("value",w.opt("value")));
                }break;
            }
            default: throw new IOException("Unsupported tool");
        }
        JSONObject output=new JSONObject().put("source",source).put("retrieved_epoch_ms",System.currentTimeMillis()).put("count",rows.length()).put("rows",rows);
        if(output.toString().length()>48000)throw new IOException("Result too long");
        SQLiteDatabase db=context.openOrCreateDatabase("research.db",Context.MODE_PRIVATE,null);
        try{
            db.execSQL("CREATE TABLE IF NOT EXISTS agent_results (id INTEGER PRIMARY KEY AUTOINCREMENT, source TEXT, retrieved INTEGER, result TEXT)");
            ContentValues v=new ContentValues();v.put("source",source);v.put("retrieved",System.currentTimeMillis());v.put("result",output.toString());db.insertOrThrow("agent_results",null,v);
        }finally{db.close();}
        return output;
    }
}
