package com.statuskeeper.local;
import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageButton;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
@RunWith(AndroidJUnit4.class)
public class MediaSelectionIndicatorTest {
 @Test public void selectionAndRecycledCellReset(){
   var instrumentation=InstrumentationRegistry.getInstrumentation();
   instrumentation.runOnMainSync(()->{
     Context base=instrumentation.getTargetContext();
     Context themed=new android.view.ContextThemeWrapper(base,R.style.AppTheme);
     View card=LayoutInflater.from(themed).inflate(R.layout.item_status,null,false);
     ImageButton button=card.findViewById(R.id.selectionIndicator);
     View outline=card.findViewById(R.id.selectionOutline);
     View video=card.findViewById(R.id.videoBadge);
     AtomicInteger clicks=new AtomicInteger();
     MediaSelectionIndicator.bind(card,true,0xff6750d9,clicks::incrementAndGet);
     assertTrue(button.isSelected());assertEquals(View.VISIBLE,outline.getVisibility());
     assertEquals(themed.getString(R.string.media_deselect),button.getContentDescription());
     assertEquals(View.VISIBLE,video.getVisibility());button.performClick();assertEquals(1,clicks.get());
     video.setVisibility(View.GONE);
     MediaSelectionIndicator.bind(card,false,0xff6750d9,clicks::incrementAndGet);
     assertFalse(button.isSelected());assertEquals(View.GONE,outline.getVisibility());assertNull(outline.getBackground());
     assertEquals(themed.getString(R.string.media_select),button.getContentDescription());
     assertEquals(View.GONE,video.getVisibility());button.performClick();assertEquals(2,clicks.get());
   });
 }
}
