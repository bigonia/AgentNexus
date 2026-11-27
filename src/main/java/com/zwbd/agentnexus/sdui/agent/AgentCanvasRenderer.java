package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.orchestration.runtime.IndexedImageEncoder.IndexedFrame;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.font.TextLayout;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.*;

/** Pure rendering: both preview and execution consume the same quantized frames. */
@Component
public class AgentCanvasRenderer {
    private final List<Font> fonts;

    public AgentCanvasRenderer(@Value("${sdui.agent.canvas.font-files:}") String files) {
        List<Font> loaded = new ArrayList<>();
        for (String file : files.split(",")) {
            if (file.isBlank()) continue;
            try { loaded.add(Font.createFont(Font.TRUETYPE_FONT, Path.of(file.trim()).toFile())); }
            catch (Exception e) { throw new IllegalStateException("Canvas 字体加载失败，请检查配置的字体文件", e); }
        }
        if (loaded.isEmpty()) {
            loaded.add(new Font(Font.MONOSPACED, Font.PLAIN, 12));
            loaded.addAll(Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment().getAllFonts()));
        }
        fonts = List.copyOf(loaded);
    }

    public record Rendered(int resolution, int colorBits, int width, int height, int fps,
                           List<IndexedFrame> frames, List<Map<String, Object>> metadata,
                           List<String> previews) {
        public Map<String, Object> detail(boolean preview) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("resolution", resolution); d.put("colorBits", colorBits);
            d.put("outputWidth", width); d.put("outputHeight", height);
            d.put("frames", frames.size()); if (frames.size() > 1) d.put("fps", fps);
            d.put("resampling", "nearest_neighbor"); d.put("frameMetadata", metadata);
            if (preview) d.put("previewPng", previews);
            return d;
        }
    }

    public static class RenderFailure extends IllegalArgumentException {
        public final String code;
        public RenderFailure(String code, String message) { super(message); this.code = code; }
    }

    public Rendered render(Map<String, Object> input, int width, int height) {
        keys(input, Set.of("resolution", "colorBits", "fps", "text", "commands", "frames"));
        int size = integer(input.getOrDefault("resolution", 128), "resolution");
        int bits = integer(input.getOrDefault("colorBits", 4), "colorBits");
        if (!Set.of(16, 32, 64, 128).contains(size)) throw invalid("resolution 必须为 16/32/64/128");
        if (!Set.of(1, 2, 4).contains(bits)) throw invalid("colorBits 必须为 1/2/4");
        List<?> definitions;
        if (input.containsKey("frames")) {
            if (input.containsKey("text") || input.containsKey("commands")) throw invalid("frames 不能与顶层 text/commands 同时使用");
            if (!(input.get("frames") instanceof List<?> list) || list.isEmpty() || list.size() > 120)
                throw invalid("frames 必须包含 1～120 帧");
            definitions = list;
        } else {
            Map<String, Object> single = new LinkedHashMap<>();
            for (String key : List.of("text", "commands")) if (input.containsKey(key)) single.put(key, input.get(key));
            definitions = List.of(single);
        }
        if (definitions.size() == 1 && input.containsKey("fps")) throw invalid("单帧无需 fps，请移除该参数");
        int fps = integer(input.getOrDefault("fps", 10), "fps");
        if (fps < 1 || fps > 30) throw invalid("fps 必须为 1～30");
        List<IndexedFrame> frames = new ArrayList<>();
        List<String> previews = new ArrayList<>();
        List<Map<String, Object>> metadata = new ArrayList<>();
        for (Object definition : definitions) {
            if (!(definition instanceof Map<?, ?> raw)) throw invalid("每帧必须为 text/commands 对象");
            Map<String, Object> frame = new LinkedHashMap<>();
            raw.forEach((k,v) -> frame.put(String.valueOf(k), v));
            keys(frame, Set.of("text", "commands"));
            if (frame.isEmpty()) throw invalid("每帧必须提供 text 或 commands");
            BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            Map<String, Object> meta = new LinkedHashMap<>();
            try {
                g.setColor(Color.BLACK); g.fillRect(0,0,size,size);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
                if (frame.containsKey("commands")) draw(g, frame.get("commands"), size);
                if (frame.containsKey("text")) meta.put("fontSize", text(g, frame.get("text"), size));
            } finally { g.dispose(); }
            BufferedImage output = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            g = output.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                g.drawImage(image, 0, 0, width, height, null);
            } finally { g.dispose(); }
            int colors = 1 << bits;
            int[] palette = new int[colors];
            for (int i=0;i<colors;i++) {
                int rgb = color(i, bits);
                palette[i] = (((rgb>>16)&255)>>3)<<11 | (((rgb>>8)&255)>>2)<<5 | ((rgb&255)>>3);
            }
            byte[] packed = new byte[(width*height*bits+7)/8];
            for (int y=0;y<height;y++) for (int x=0;x<width;x++) {
                int rgb = output.getRGB(x,y); int best=0, distance=Integer.MAX_VALUE;
                for (int i=0;i<colors;i++) {
                    int c=color(i,bits), dr=((rgb>>16)&255)-((c>>16)&255), dg=((rgb>>8)&255)-((c>>8)&255), db=(rgb&255)-(c&255);
                    int dist=dr*dr+dg*dg+db*db; if(dist<distance){distance=dist;best=i;}
                }
                int offset=(y*width+x)*bits; packed[offset/8] |= (byte)(best << (8-bits-offset%8));
                int c=palette[best], r=(c>>11)&31, green=(c>>5)&63, b=c&31;
                output.setRGB(x,y, ((r*255/31)<<16)|((green*255/63)<<8)|(b*255/31));
            }
            frames.add(new IndexedFrame(width,height,palette,packed));
            try { ByteArrayOutputStream bytes=new ByteArrayOutputStream(); ImageIO.write(output,"png",bytes); previews.add(Base64.getEncoder().encodeToString(bytes.toByteArray())); }
            catch (java.io.IOException e) { throw new IllegalStateException("Canvas PNG 编码失败",e); }
            meta.put("missingGlyphs", List.of()); meta.put("overflow", false); metadata.add(meta);
        }
        return new Rendered(size,bits,width,height,fps,frames,metadata,previews);
    }

    private int text(Graphics2D g, Object value, int size) {
        if (!(value instanceof String text) || text.isBlank() || text.length()>500) throw invalid("text 必须为非空字符串，最多 500 个 UTF-16 单元");
        Set<String> missing = new LinkedHashSet<>();
        text.codePoints().forEach(cp -> {
            if (cp=='\n') return;
            if (Character.isISOControl(cp)) throw invalid("text 仅支持换行，不支持其他控制字符");
            if (fonts.stream().noneMatch(f->f.canDisplay(cp))) missing.add(new String(Character.toChars(cp))+" U+"+Integer.toHexString(cp).toUpperCase());
        });
        if (!missing.isEmpty()) throw new RenderFailure("missing_glyphs", "字体不支持字符："+String.join(", ",missing));
        String[] lines=text.split("\n",-1); int margin=Math.max(2,size/16);
        for(int fontSize=Math.min(32,size-2*margin);fontSize>=8;fontSize--) {
            List<TextLayout> layouts=new ArrayList<>(); float total=0; boolean fits=true;
            for(String line:lines) {
                String actual=line.isEmpty()?" ":line;
                java.text.AttributedString attributed=new java.text.AttributedString(actual);
                for(int i=0;i<actual.length();) {
                    int cp=actual.codePointAt(i), end=i+Character.charCount(cp);
                    Font font=fonts.stream().filter(f->f.canDisplay(cp)).findFirst().orElse(fonts.get(0));
                    attributed.addAttribute(java.awt.font.TextAttribute.FONT,font.deriveFont((float)fontSize),i,end);i=end;
                }
                TextLayout layout=new TextLayout(attributed.getIterator(),g.getFontRenderContext());
                if(Math.max(layout.getAdvance(),layout.getBounds().getMaxX())-Math.min(0,layout.getBounds().getMinX())>size-2*margin) fits=false;
                total+=layout.getAscent()+layout.getDescent()+layout.getLeading()+1;layouts.add(layout);
            }
            if(!fits || total>size-2*margin) continue;
            float y=(size-total)/2;
            g.setColor(Color.WHITE);
            for(TextLayout layout:layouts){y+=layout.getAscent();layout.draw(g,(float)((size-(Math.max(layout.getAdvance(),layout.getBounds().getMaxX())-Math.min(0,layout.getBounds().getMinX())))/2-Math.min(0,layout.getBounds().getMinX())),y);y+=layout.getDescent()+layout.getLeading()+1;}
            return fontSize;
        }
        throw new RenderFailure("text_overflow","文字在最小字号 8 下仍无法完整容纳，请缩短内容、显式换行或提高 resolution");
    }

    private void draw(Graphics2D g,Object value,int size) {
        if(!(value instanceof List<?> list) || list.isEmpty() || list.size()>256) throw invalid("commands 必须为 1～256 项数组");
        for(Object raw:list) {
            if(!(raw instanceof Map<?,?> m)) throw invalid("绘制命令必须为对象");
            String type=String.valueOf(m.get("type"));
            Set<String> allowed=switch(type){case "pixel"->Set.of("type","x","y","color");case "line"->Set.of("type","x","y","x2","y2","color");case "rect"->Set.of("type","x","y","width","height","color","fill");case "circle"->Set.of("type","x","y","radius","color","fill");default->throw invalid("未知绘制命令："+type);};
            keys(m,allowed);int x=integer(m.get("x"),"x"),y=integer(m.get("y"),"y"); point(x,y,size);
            Object color=m.containsKey("color")?m.get("color"):"#FFFFFF";
            if(!(color instanceof String c) || !c.matches("#[0-9a-fA-F]{6}")) throw invalid("color 必须为 #RRGGBB");
            g.setColor(Color.decode((String)color));
            if(m.containsKey("fill") && !(m.get("fill") instanceof Boolean)) throw invalid("fill 必须为 boolean");
            boolean fill=Boolean.TRUE.equals(m.get("fill"));
            switch(type) {
                case "pixel"->g.fillRect(x,y,1,1);
                case "line"->{int x2=integer(m.get("x2"),"x2"),y2=integer(m.get("y2"),"y2");point(x2,y2,size);g.drawLine(x,y,x2,y2);}
                case "rect"->{int w=integer(m.get("width"),"width"),h=integer(m.get("height"),"height");if(w<1||h<1||w>size-x||h>size-y)throw invalid("矩形越界或尺寸无效");if(fill)g.fillRect(x,y,w,h);else g.drawRect(x,y,w-1,h-1);}
                case "circle"->{int r=integer(m.get("radius"),"radius");if(r<1||r>x||r>y||r>=size-x||r>=size-y)throw invalid("圆越界或半径无效");if(fill)g.fillOval(x-r,y-r,r*2+1,r*2+1);else g.drawOval(x-r,y-r,r*2,r*2);}
            }
        }
    }
    private static int color(int index,int bits){if(bits<4){int c=index*255/((1<<bits)-1);return c<<16|c<<8|c;}return ((index>>2)*85)<<16|(((index>>1)&1)*255)<<8|(index&1)*255;}
    private static void point(int x,int y,int size){if(x<0||y<0||x>=size||y>=size)throw invalid("坐标超出逻辑画布");}
    public static int integer(Object value,String name){try{if(value instanceof Number n)return new java.math.BigDecimal(n.toString()).intValueExact();}catch(ArithmeticException|NumberFormatException ignored){}throw invalid(name+" 必须为整数");}
    private static void keys(Map<?,?> map,Set<String> allowed){for(Object key:map.keySet())if(!allowed.contains(key))throw invalid("未知参数："+key);}
    private static RenderFailure invalid(String message){return new RenderFailure("invalid_value",message);}
}
