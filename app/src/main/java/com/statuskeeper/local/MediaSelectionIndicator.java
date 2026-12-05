package com.statuskeeper.local;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.ImageButton;

/** Bind every state, including deselection when a GridView cell is recycled. */
final class MediaSelectionIndicator {
    private MediaSelectionIndicator(){}
    static void bind(View card, boolean selected, int accent, Runnable toggle){
        ImageButton indicator=card.findViewById(R.id.selectionIndicator);
        View outline=card.findViewById(R.id.selectionOutline);
        indicator.setImageResource(selected?R.drawable.ic_selection_checked:R.drawable.ic_selection_empty);
        indicator.setSelected(selected);
        indicator.setContentDescription(card.getResources().getString(selected?R.string.media_deselect:R.string.media_select));
        indicator.setOnClickListener(v->toggle.run());
        if(selected){
            GradientDrawable edge=new GradientDrawable();
            edge.setColor(Color.TRANSPARENT);
            edge.setStroke(Math.max(1,Math.round(3*card.getResources().getDisplayMetrics().density)),accent);
            edge.setCornerRadius(12*card.getResources().getDisplayMetrics().density);
            outline.setBackground(edge);
            outline.setVisibility(View.VISIBLE);
        }else{
            outline.setBackground(null);
            outline.setVisibility(View.GONE);
        }
        card.setAlpha(1f);
    }
}
