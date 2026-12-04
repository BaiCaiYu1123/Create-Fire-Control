package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.client.StabilizerControllerScreen;
import com.hooya.stabilizedturret.client.armor.ArmorEditorTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import java.util.List;
import java.util.function.Consumer;

/** Modal inside the current editor, so its menu, camera and undo history remain available. */
public final class FaceSavePrompt {
    private Consumer<Boolean> answer;
    private List<Button> buttons=List.of();
    private int left,top,width,height,focus=1,screenWidth,screenHeight;

    public boolean active(){return answer!=null;}
    public void open(Consumer<Boolean> answer){
        this.answer=answer;
        buttons=List.of();
        focus=1;
    }
    private void choose(boolean yes){
        var callback=answer;
        answer=null;
        buttons=List.of();
        if(callback!=null)callback.accept(yes);
    }
    private void layout(int screenWidth,int screenHeight){
        if(!buttons.isEmpty()&&this.screenWidth==screenWidth&&this.screenHeight==screenHeight)return;
        this.screenWidth=screenWidth;this.screenHeight=screenHeight;
        var font=Minecraft.getInstance().font;
        width=Math.min(270,screenWidth-20);
        height=62+font.split(message(),width-28).size()*font.lineHeight;
        left=(screenWidth-width)/2;top=(screenHeight-height)/2;
        int buttonWidth=(width-34)/2;
        buttons=List.of(
            StabilizerControllerScreen.createBrassButton(Component.translatable("gui.yes"),b->choose(true),
                left+12,top+height-30,buttonWidth,18,true),
            StabilizerControllerScreen.createBrassButton(Component.translatable("gui.no"),b->choose(false),
                left+22+buttonWidth,top+height-30,buttonWidth,18,false));
        buttons.get(focus).setFocused(true);
    }
    private static Component message(){
        return Component.translatable("screen.create_fire_control.polyhedron.face_save_confirm");
    }
    public void render(GuiGraphics graphics,int mouseX,int mouseY,float partial,int width,int height){
        if(!active())return;
        layout(width,height);
        graphics.flush();
        graphics.pose().pushPose();
        graphics.pose().translate(0,0,700);
        graphics.fill(0,0,width,height,0x88000000);
        ArmorEditorTheme.inset(graphics,left,top,left+this.width,top+this.height);
        graphics.drawWordWrap(Minecraft.getInstance().font,message(),left+14,top+15,this.width-28,0xff3d382f);
        for(var button:buttons)button.render(graphics,mouseX,mouseY,partial);
        graphics.flush();
        graphics.pose().popPose();
    }
    public boolean mouseClicked(double x,double y,int button){
        if(!active())return false;
        for(var choice:buttons)if(choice.mouseClicked(x,y,button))break;
        return true;
    }
    public boolean keyPressed(int key,int scan,int modifiers){
        if(!active())return false;
        if(key==GLFW.GLFW_KEY_ESCAPE){choose(false);return true;}
        if(key==GLFW.GLFW_KEY_TAB||key==GLFW.GLFW_KEY_LEFT||key==GLFW.GLFW_KEY_RIGHT){
            focus=1-focus;
            for(int i=0;i<buttons.size();i++)buttons.get(i).setFocused(i==focus);
        }else if(key==GLFW.GLFW_KEY_ENTER||key==GLFW.GLFW_KEY_KP_ENTER||key==GLFW.GLFW_KEY_SPACE){
            choose(focus==0);
        }
        return true;
    }
}
