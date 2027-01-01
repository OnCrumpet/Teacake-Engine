package org.example.texttest;
import android.app.Activity; import android.content.Context; import android.graphics.*; import android.graphics.drawable.*; import android.os.*; import android.text.*; import android.text.style.*; import android.util.Log; import android.view.*; import android.widget.*;
import java.util.*;
public class T extends Activity {
  static final String EN="The quick brown fox jumps over the lazy dog, while seventy-two extraordinary typographers argue about line breaking and hyphenation in narrow columns.";
  static StaticLayout.Builder b(CharSequence s, TextPaint p, int w){ return StaticLayout.Builder.obtain(s,0,s.length(),p,w); }
  static class V extends View {
    ArrayList<Object[]> items=new ArrayList<>(); TextPaint p=new TextPaint(Paint.ANTI_ALIAS_FLAG), small=new TextPaint(Paint.ANTI_ALIAS_FLAG);
    void add(String n, Layout l){ items.add(new Object[]{n,l}); }
    V(Context c){ super(c); p.setTextSize(15); p.setColor(0xff202020); small.setTextSize(10); small.setColor(0xffc00000); int w=230;
      add("simple",b(EN,p,w).build());
      add("high quality",b(EN,p,w).setBreakStrategy(1).build());
      add("balanced",b(EN,p,w).setBreakStrategy(2).build());
      add("justified",b(EN,p,w).setJustificationMode(1).setBreakStrategy(1).build());
      add("center, spacing 4 x1.2",b(EN,p,w).setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(4,1.2f).build());
      add("max 3 lines, ellipsis",b(EN,p,w).setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).build());
      add("opposite + indents",b(EN,p,w).setIndents(new int[]{40,20,0},new int[]{0,20,40}).build());
      add("Arabic",b("السلام عليكم ورحمة الله وبركاته، هذا نص تجريبي طويل 123 لاختبار الأسطر",p,w).build());
      add("Hebrew + English",b("שלום עולם, this is mixed טקסט עם English words 42",p,w).build());
      add("CJK",b("吾輩は猫である。名前はまだ無い。どこで生れたかとんと見当がつかぬ。",p,w).build());
      add("Thai",b("สวัสดีชาวโลกนี่คือข้อความทดสอบสำหรับการตัดบรรทัดภาษาไทย",p,w).build());
      add("emoji",b("Emoji 😀 👨‍👩‍👧‍👦 🇩🇪 👍🏽 in a line, ❤️ and plain text after it 1️⃣",p,w).build());
      add("soft hyphen",b("Donau\u00addampf\u00adschiff\u00adfahrts\u00adgesell\u00adschaft und Silben\u00adtrennung",p,110).setHyphenationFrequency(1).build());
      SpannableStringBuilder s=new SpannableStringBuilder("Bold italic color background underline strike link big small super sub mono end.");
      Object[] sp={new StyleSpan(Typeface.BOLD),new StyleSpan(Typeface.ITALIC),new ForegroundColorSpan(0xffd02020),new BackgroundColorSpan(0xffffe060),new UnderlineSpan(),new StrikethroughSpan(),new URLSpan("http://a.b"),new RelativeSizeSpan(1.8f),new RelativeSizeSpan(.7f),new SuperscriptSpan(),new SubscriptSpan(),new TypefaceSpan("monospace")};
      int at=0; for(Object o:sp){int e=s.toString().indexOf(' ',at); s.setSpan(o,at,e,33); at=e+1;} add("spans",b(s,p,w).build());
      SpannableString bl=new SpannableString("First bullet with a long text that wraps\nSecond bullet\nQuote with some more words in it to wrap");
      bl.setSpan(new BulletSpan(10,0xff2060d0),0,41,33); bl.setSpan(new BulletSpan(10,0xff2060d0),41,55,33); bl.setSpan(new QuoteSpan(0xff20a040),55,bl.length(),33); add("bullets, quote",b(bl,p,w).build());
      SpannableString im=new SpannableString("An image X in the middle of the text, tall enough to move lines"); ColorDrawable d=new ColorDrawable(0xff8040c0); d.setBounds(0,0,30,30); im.setSpan(new ImageSpan(d),9,10,33); add("image",b(im,p,w).build());
      add("tabs",b("a\tb\tc\nlonger\tx\ty",p,w).build());
      TextPaint ls=new TextPaint(p); ls.setLetterSpacing(.15f); add("letter spacing",b("Letter spacing of fifteen percent over two lines",ls,w).build());
      TextPaint un=new TextPaint(p); un.setUnderlineText(true); add("underlined paint",b("Underlined by the paint",un,w).build());
      SpannableStringBuilder dy=new SpannableStringBuilder("Dynamic text"); DynamicLayout dl=DynamicLayout.Builder.obtain(dy,p,w).build(); dy.append(" that grew by many words after its layout was made\nand a second paragraph"); dy.delete(0,8); add("dynamic",dl);
      BoringLayout.Metrics m=BoringLayout.isBoring("Boring one-liner",p); add("boring "+(m!=null),BoringLayout.make("Boring one-liner",p,w,Layout.Alignment.ALIGN_CENTER,1,0,m,true));
    }
    protected void onMeasure(int a,int b2){ setMeasuredDimension(1000,760); }
    protected void onDraw(Canvas c){ c.drawColor(0xffffffff); float x=8,y=4; for(Object[] i:items){ Layout l=(Layout)i[1]; int h=l.getHeight()+20; if(y+h>755){y=4;x+=248;} c.drawText((String)i[0],x,y+10,small); c.save(); c.translate(x,y+14); Paint r=new Paint(); r.setColor(0xfff0f4ff); c.drawRect(0,0,l.getWidth(),l.getHeight(),r); l.draw(c); c.restore(); y+=h; } }
  }
  static String dump(Layout l){ StringBuilder o=new StringBuilder(); for(int i=0;i<l.getLineCount();i++) o.append(l.getLineEnd(i)).append('/').append(String.format(Locale.ROOT,"%.1f",l.getLineWidth(i))).append(' '); return o+"h"+l.getHeight(); }
  interface R{void run(int i);}
  static void time(StringBuilder o,String n,int c,R r){ long t=System.nanoTime(); for(int i=0;i<c;i++) r.run(i); String s=String.format(Locale.ROOT,"%s: %.1f us each",n,(System.nanoTime()-t)/1000.0/c); Log.i("TEXTTEST",s); o.append(s).append('\n'); }
  static String bench(){ StringBuilder o=new StringBuilder(); TextPaint p=new TextPaint(1); p.setTextSize(15); Random r=new Random(1); String[] words=(EN+" alpha beta gamma delta epsilon zeta eta theta iota kappa lambda sigma omega river mountain valley window kernel driver").split(" ");
    String[] t=new String[1000]; for(int i=0;i<t.length;i++){ StringBuilder s=new StringBuilder(); for(int k=0;k<40;k++) s.append(words[r.nextInt(words.length)]).append(' '); t[i]=s.toString(); }
    String[] u=new String[1000]; for(int i=0;i<u.length;i++) u[i]="Entry "+r.nextInt()+" x"+r.nextInt(99999);
    Layout[] l=new Layout[t.length];
    for(int round=0;round<3;round++){
      time(o,"#"+round+" new paragraph, 40 words",t.length,i->l[i]=b(t[i],p,300).build());
      time(o,"#"+round+" short unique label",u.length,i->b(u[i],p,300).build());
      time(o,"#"+round+" measureText short",u.length,i->p.measureText(u[i]));
    }
    Bitmap bm=Bitmap.createBitmap(300,200,Bitmap.Config.ARGB_8888); Canvas c=new Canvas(bm);
    for(int round=0;round<2;round++) time(o,"#"+round+" draw paragraph",300,i->l[i].draw(c));
    return o.toString(); }
  public void onCreate(Bundle x){ super.onCreate(x); V v=new V(this); for(Object[] i:v.items) Log.i("TEXTTEST",i[0]+": "+dump((Layout)i[1]));
    String m=getIntent().getStringExtra("bench"); setContentView(v);
    new Handler().postDelayed(()->{ bench(); Log.i("TEXTTEST","done"); },1500); }
}
