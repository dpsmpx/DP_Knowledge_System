/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Single atomic authenticated history, newest first. V1 single-checkpoint
 * plaintext is still readable; no eager migration. AAD/key/file stay unchanged. */
final class KnowledgePersonalizationHistory {
    static final int MAX_VERSIONS=3;
    static final int MAX_BYTES=12+MAX_VERSIONS*(4+KnowledgePersonalizationModel.MAX_CHECKPOINT_BYTES);
    private static final int MAGIC=0x44504836, SCHEMA=1, LEGACY_MAGIC=0x44504d36;
    private KnowledgePersonalizationHistory() {}

    static List<KnowledgePersonalizationModel.Checkpoint> prepend(
            List<KnowledgePersonalizationModel.Checkpoint> history,
            KnowledgePersonalizationModel.Checkpoint current) throws IOException {
        if(history==null || history.size()>MAX_VERSIONS || current==null)
            throw new IOException("Invalid history");
        final List<KnowledgePersonalizationModel.Checkpoint> result=new ArrayList<>();
        final Set<String> seen=new HashSet<>();
        result.add(current);seen.add(current.version);
        for(KnowledgePersonalizationModel.Checkpoint old:history){
            if(old==null)throw new IOException("Invalid version");
            if(seen.add(old.version)&&result.size()<MAX_VERSIONS)result.add(old);
        }
        return Collections.unmodifiableList(result);
    }

    static byte[] encode(List<KnowledgePersonalizationModel.Checkpoint> history)throws Exception{
        if(history==null||history.isEmpty()||history.size()>MAX_VERSIONS)
            throw new IOException("Invalid history count");
        final Set<String> seen=new HashSet<>();
        final ByteArrayOutputStream buffer=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(buffer)){
            out.writeInt(MAGIC);out.writeInt(SCHEMA);out.writeInt(history.size());
            for(KnowledgePersonalizationModel.Checkpoint row:history){
                if(row==null||!seen.add(row.version))throw new IOException("Duplicate history version");
                byte[] frame=KnowledgePersonalizationModel.encodeCheckpoint(row.labels,row.model);
                try{
                    if(!KnowledgePersonalizationModel.decodeCheckpoint(frame).version.equals(row.version))
                        throw new IOException("Version content mismatch");
                    out.writeInt(frame.length);out.write(frame);
                }finally{Arrays.fill(frame,(byte)0);}
            }
        }
        byte[] bytes=buffer.toByteArray();
        if(bytes.length>MAX_BYTES)throw new IOException("History too large");
        return bytes;
    }

    static List<KnowledgePersonalizationModel.Checkpoint> decode(byte[] bytes)throws Exception{
        if(bytes==null||bytes.length<12||bytes.length>MAX_BYTES)
            throw new IOException("Invalid history length");
        if(ByteBuffer.wrap(bytes).getInt()==LEGACY_MAGIC)
            return Collections.singletonList(KnowledgePersonalizationModel.decodeCheckpoint(bytes));
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(bytes))){
            if(in.readInt()!=MAGIC||in.readInt()!=SCHEMA)throw new IOException("Invalid history schema");
            final int count=in.readInt();
            if(count<1||count>MAX_VERSIONS)throw new IOException("Invalid version count");
            final List<KnowledgePersonalizationModel.Checkpoint> result=new ArrayList<>();
            final Set<String> seen=new HashSet<>();
            for(int i=0;i<count;i++){
                final int size=in.readInt();
                if(size<13||size>KnowledgePersonalizationModel.MAX_CHECKPOINT_BYTES||size>in.available())
                    throw new IOException("Invalid version length");
                byte[] frame=new byte[size];
                try{
                    in.readFully(frame);
                    final KnowledgePersonalizationModel.Checkpoint checkpoint=
                            KnowledgePersonalizationModel.decodeCheckpoint(frame);
                    if(!seen.add(checkpoint.version))throw new IOException("Duplicate version");
                    result.add(checkpoint);
                }finally{Arrays.fill(frame,(byte)0);}
            }
            if(in.read()!=-1)throw new IOException("Trailing history bytes");
            return Collections.unmodifiableList(result);
        }
    }
}
