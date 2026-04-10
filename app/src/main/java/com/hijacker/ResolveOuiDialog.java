package com.hijacker;

import android.app.AlertDialog;
import android.app.Dialog;
import android.app.DialogFragment;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Runs {@link MacVendorFallback#resolvePendingBatch} with a horizontal progress bar and status text.
 */
public class ResolveOuiDialog extends DialogFragment{

    private TextView statusView;
    private ProgressBar progressBar;
    private volatile boolean finished;
    private boolean batchPosted;

    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState){
        View v = getActivity().getLayoutInflater().inflate(R.layout.resolve_oui_dialog, null);
        statusView = v.findViewById(R.id.resolve_oui_status);
        progressBar = v.findViewById(R.id.resolve_oui_progress);
        statusView.setText(getString(R.string.resolve_oui_starting));

        AlertDialog.Builder b = new AlertDialog.Builder(getActivity());
        b.setTitle(R.string.resolve_pending_oui_title);
        b.setView(v);
        b.setNegativeButton(R.string.cancel, new DialogInterface.OnClickListener(){
            @Override
            public void onClick(DialogInterface dialog, int which){}
        });
        b.setCancelable(false);
        AlertDialog d = b.create();
        d.setOnShowListener(new DialogInterface.OnShowListener(){
            @Override
            public void onShow(DialogInterface di){
                AlertDialog ad = (AlertDialog) di;
                ad.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener(){
                    @Override
                    public void onClick(View view){
                        if(!finished){
                            MacVendorFallback.cancelResolveBatch();
                        }
                        dismiss();
                    }
                });
            }
        });
        return d;
    }

    @Override
    public void onStart(){
        super.onStart();
        if(batchPosted){
            return;
        }
        if(!MacVendorFallback.resolvePendingBatch(new MacVendorFallback.BatchListener(){
            @Override
            public void onProgress(final int index1Based, final int total, final String oui, final String detail){
                if(getActivity() == null) return;
                getActivity().runOnUiThread(new Runnable(){
                    @Override
                    public void run(){
                        if(progressBar != null){
                            progressBar.setMax(Math.max(1, total));
                            progressBar.setProgress(index1Based);
                        }
                        if(statusView != null){
                            if("offline".equals(detail)){
                                statusView.setText(getString(R.string.resolve_oui_offline));
                            }else{
                                statusView.setText(getString(R.string.resolve_oui_progress_fmt, index1Based, total, oui, detail));
                            }
                        }
                    }
                });
            }

            @Override
            public void onComplete(final int resolved, final int notFound, final int skippedHadVendor, final int stoppedDailyCap, final boolean cancelled, final boolean offlineNoNet){
                if(getActivity() == null) return;
                getActivity().runOnUiThread(new Runnable(){
                    @Override
                    public void run(){
                        finished = true;
                        if(statusView != null){
                            if(offlineNoNet){
                                statusView.setText(getString(R.string.resolve_oui_offline));
                            }else{
                                String suffix = cancelled ? getString(R.string.resolve_oui_cancelled_suffix) : "";
                                statusView.setText(getString(R.string.resolve_oui_done, resolved, notFound, skippedHadVendor, stoppedDailyCap, suffix));
                            }
                        }
                        if(progressBar != null && progressBar.getMax() > 0){
                            progressBar.setProgress(progressBar.getMax());
                        }
                        AlertDialog ad = (AlertDialog) getDialog();
                        if(ad != null){
                            ad.getButton(AlertDialog.BUTTON_NEGATIVE).setText(R.string.close);
                            ad.setCancelable(true);
                        }
                        refreshSettingsSummary();
                    }
                });
            }
        })){
            if(getActivity() != null){
                Toast.makeText(getActivity(), R.string.resolve_oui_busy, Toast.LENGTH_SHORT).show();
            }
            dismiss();
            return;
        }
        batchPosted = true;
    }

    private void refreshSettingsSummary(){
        if(!(getActivity() instanceof MainActivity)) return;
        android.app.Fragment f = getActivity().getFragmentManager().findFragmentById(R.id.fragment1);
        if(f instanceof SettingsFragment){
            ((SettingsFragment) f).refreshPendingOuiSummary();
        }
    }
}
