/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.widget.EditText;
import android.widget.Toast;
import net.gsantner.markor.R;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Manual labels and separate fit/evaluation; explicit encrypted checkpoint only. */
final class KnowledgePersonalizationDialog {
    private final KnowledgeHubActivity activity;
    private final File notebook;
    private final ExecutorService worker;
    private final KnowledgeSpecializedReviewSession session;
    private final List<KnowledgePersonalizationModel.Example> labels = new ArrayList<>();
    private KnowledgePersonalizationModel.Model model;
    private boolean busy;

    KnowledgePersonalizationDialog(KnowledgeHubActivity activity, File notebook, ExecutorService worker) {
        this.activity=activity; this.notebook=notebook; this.worker=worker;
        session=KnowledgeSpecializedReviewSession.begin(activity, notebook);
    }

    private boolean allowed() { return session.allowed() && activity.personalizationAllowed(notebook); }
    private boolean live() { return session.isOpen() && activity.personalizationAllowed(notebook); }
    private String s(int id) { return activity.getString(id); }
    private void message(int id) { if (allowed()) Toast.makeText(activity,id,Toast.LENGTH_LONG).show(); }

    void show() {
        if (!allowed()) {
            Toast.makeText(activity,R.string.knowledge_personalization_unavailable,Toast.LENGTH_LONG).show();
            return;
        }
        session.builder().setTitle(R.string.knowledge_personalization)
                .setMessage(R.string.knowledge_personalization_intro)
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.knowledge_personalization_start,(d,w)->home()).show();
    }

    private void home() {
        if (!allowed() || busy) return;
        int positive=0;
        for (KnowledgePersonalizationModel.Example row: labels) if(row.relevant) positive++;
        final String[] items={s(R.string.knowledge_personalization_add),s(R.string.knowledge_personalization_train),
                s(R.string.knowledge_personalization_compare),s(R.string.knowledge_personalization_undo),
                s(R.string.knowledge_personalization_reset),
                s(R.string.knowledge_personalization_checkpoint_save),
                s(R.string.knowledge_personalization_checkpoint_load),
                s(R.string.knowledge_personalization_checkpoint_delete)};
        session.builder().setTitle(activity.getString(R.string.knowledge_personalization_summary,
                labels.size(),KnowledgePersonalizationModel.MAX_LABELS,positive))
                .setItems(items,(d,w)->{
                    if(!allowed()||busy)return;
                    switch(w){
                        case 0: query(); break;
                        case 1: confirmTrain(); break;
                        case 2: compare(); break;
                        case 3: if(!labels.isEmpty()){labels.remove(labels.size()-1);model=null;} home(); break;
                        case 4: session.builder(this::home).setMessage(R.string.knowledge_personalization_reset_confirm)
                                .setNegativeButton(android.R.string.cancel,(x,y)->home())
                                .setPositiveButton(R.string.knowledge_personalization_reset,(x,y)->{
                                    labels.clear();model=null;home();}).show(); break;
                        case 5: saveCheckpoint(); break;
                        case 6: loadCheckpoint(); break;
                        case 7: deleteCheckpoint(); break;
                    }
                }).setNegativeButton(android.R.string.cancel,(d,w)->{labels.clear();model=null;session.close();})
                .setOnCancelListener(d->{labels.clear();model=null;session.close();}).show();
    }

    private void query() {
        if(labels.size()>=KnowledgePersonalizationModel.MAX_LABELS){message(R.string.knowledge_personalization_limit);home();return;}
        final EditText text=new EditText(activity);
        text.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        text.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(1200)});
        text.setSaveEnabled(false);
        session.builder(this::home).setTitle(R.string.knowledge_personalization_query).setView(text)
                .setNegativeButton(android.R.string.cancel,(d,w)->home())
                .setPositiveButton(R.string.knowledge_llm_continue,(d,w)->{
                    final String q=text.getText().toString().trim();
                    text.setText("");
                    if(q.isEmpty()){home();return;}
                    final int generation=activity.personalizationGeneration();
                    async(()->activity.personalizationCandidates(q,session,generation),rows->{
                        if(rows.isEmpty()){message(R.string.knowledge_personalization_empty);home();}
                        else candidate(q,rows,0,generation);
                    },R.string.knowledge_personalization_failed);
                }).show();
    }

    private void candidate(String question,List<KnowledgeHubActivity.PersonalizationCandidate> rows,int pos,int generation) {
        if(!allowed())return;
        if(activity.personalizationGeneration()!=generation){message(R.string.knowledge_personalization_stale);home();return;}
        if(pos>=rows.size()||labels.size()>=KnowledgePersonalizationModel.MAX_LABELS){home();return;}
        final KnowledgeHubActivity.PersonalizationCandidate item=rows.get(pos);
        final Runnable next=()->candidate(question,rows,pos+1,generation);
        session.builder(this::home)
                .setTitle(activity.getString(R.string.knowledge_personalization_candidate,pos+1,rows.size(),item.rank))
                .setMessage(question+"\n\n"+item.path+"\n\n"+item.excerpt)
                .setPositiveButton(R.string.knowledge_personalization_relevant,(d,w)->label(question,item,true,generation,next))
                .setNegativeButton(R.string.knowledge_personalization_irrelevant,(d,w)->label(question,item,false,generation,next))
                .setNeutralButton(R.string.knowledge_personalization_skip,(d,w)->next.run()).show();
    }

    private void label(String question,KnowledgeHubActivity.PersonalizationCandidate item,boolean relevant,
            int generation,Runnable next) {
        async(()->{
            if(!activity.personalizationCurrent(item,session,generation))throw new IOException("Stale excerpt");
            return new KnowledgePersonalizationModel.Example(
                    digest(KnowledgePersonalizationModel.normalize(question)),digest(item.path),
                    item.sourceDigest,KnowledgePersonalizationModel.features(question,item.excerpt,item.rank),relevant);
        },row->{
            if(activity.personalizationGeneration()!=generation){message(R.string.knowledge_personalization_stale);home();return;}
            KnowledgePersonalizationModel.put(labels,row);model=null;next.run();
        },
                R.string.knowledge_personalization_stale);
    }

    private static String digest(String value)throws Exception {
        byte[] bytes=MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder out=new StringBuilder(64);
        for(byte b:bytes){out.append(Character.forDigit((b>>>4)&15,16));out.append(Character.forDigit(b&15,16));}
        return out.toString();
    }

    private void confirmTrain() {
        final List<KnowledgePersonalizationModel.Example> snapshot=new ArrayList<>(labels);
        session.builder(this::home).setMessage(R.string.knowledge_personalization_train_confirm)
                .setNegativeButton(android.R.string.cancel,(d,w)->home())
                .setPositiveButton(R.string.knowledge_personalization_train,(d,w)->
                        async(()->KnowledgePersonalizationModel.train(KnowledgePersonalizationModel.split(snapshot),this::live),
                                fitted->{model=fitted;session.builder(this::home)
                                    .setMessage(activity.getString(R.string.knowledge_personalization_trained,
                                            fitted.trainCount,fitted.validationCount))
                                    .setPositiveButton(android.R.string.ok,(x,y)->home()).show();},
                                R.string.knowledge_personalization_insufficient)).show();
    }

    private void compare() {
        final KnowledgePersonalizationModel.Model fitted=model;
        if(fitted==null){message(R.string.knowledge_personalization_no_model);home();return;}
        async(()->KnowledgePersonalizationModel.compare(fitted,this::live),report->{
            final KnowledgePersonalizationModel.Metrics b=report.baseline,t=report.trained;
            final String result=activity.getString(R.string.knowledge_personalization_report,
                    fitted.validationCount,b.precision,t.precision,b.recall,t.recall,b.f1,t.f1,
                    b.balancedAccuracy,t.balancedAccuracy,fitted.trainMillis)
                    +"\n\n"+s(report.regressed?R.string.knowledge_personalization_regressed:R.string.knowledge_personalization_not_regressed);
            session.builder(this::home).setTitle(R.string.knowledge_personalization_compare).setMessage(result)
                    .setPositiveButton(android.R.string.ok,(d,w)->home()).show();
        },R.string.knowledge_personalization_failed);
    }

    private void saveCheckpoint() {
        final List<KnowledgePersonalizationModel.Example> snapshot=new ArrayList<>(labels);
        final KnowledgePersonalizationModel.Model fitted=model;
        session.builder(this::home).setMessage(R.string.knowledge_personalization_checkpoint_save_confirm)
                .setNegativeButton(android.R.string.cancel,(d,w)->home())
                .setPositiveButton(R.string.knowledge_personalization_checkpoint_save,(d,w)->
                        async(()->session.runWorkspace(session.workspace(),path->
                                KnowledgePersonalizationStore.save(activity,
                                        KnowledgeWorkspaceRoute.rootKey(notebook),snapshot,fitted,this::live)),
                                version->checkpointResult(R.string.knowledge_personalization_checkpoint_saved,version),
                                R.string.knowledge_personalization_checkpoint_failed)).show();
    }

    private void loadCheckpoint() {
        session.builder(this::home).setMessage(R.string.knowledge_personalization_checkpoint_load_confirm)
                .setNegativeButton(android.R.string.cancel,(d,w)->home())
                .setPositiveButton(R.string.knowledge_personalization_checkpoint_load,(d,w)->
                        async(()->session.runWorkspace(session.workspace(),path->
                                KnowledgePersonalizationStore.load(activity,
                                        KnowledgeWorkspaceRoute.rootKey(notebook),this::live)),
                                checkpoint->{
                                    labels.clear();labels.addAll(checkpoint.labels);
                                    model=checkpoint.model;
                                    checkpointResult(R.string.knowledge_personalization_checkpoint_loaded,checkpoint.version);
                                },R.string.knowledge_personalization_checkpoint_failed)).show();
    }

    private void deleteCheckpoint() {
        session.builder(this::home).setMessage(R.string.knowledge_personalization_checkpoint_delete_confirm)
                .setNegativeButton(android.R.string.cancel,(d,w)->home())
                .setPositiveButton(R.string.knowledge_personalization_checkpoint_delete,(d,w)->
                        async(()->session.runWorkspace(session.workspace(),path->{
                            KnowledgePersonalizationStore.delete(activity,
                                    KnowledgeWorkspaceRoute.rootKey(notebook),this::live);
                            return true;
                        }),ignored->{
                            labels.clear();model=null;
                            message(R.string.knowledge_personalization_checkpoint_deleted);home();
                        },R.string.knowledge_personalization_checkpoint_failed)).show();
    }

    private void checkpointResult(int id,String version) {
        session.builder(this::home).setMessage(s(id)+"\n\nSHA-256: "+version)
                .setPositiveButton(android.R.string.ok,(d,w)->home()).show();
    }

    private interface Task<T>{T run()throws Exception;}
    private <T> void async(Task<T> task,Consumer<T> success,int failure){
        if(!allowed()||busy)return;
        busy=true;
        worker.submit(()->{
            try{
                if(!live())return;
                final T value=task.run();
                activity.runOnUiThread(()->{
                    busy=false;
                    if(allowed())success.accept(value);
                });
            }catch(Exception invalid){
                activity.runOnUiThread(()->{
                    busy=false;
                    if(allowed()){message(failure);home();}
                });
            }
        });
    }
}
