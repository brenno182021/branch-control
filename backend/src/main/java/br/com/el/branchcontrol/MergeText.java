package br.com.el.branchcontrol;

import java.util.*;
import java.util.regex.Pattern;

/** Keeps all non-conflicting content and original line endings byte-for-byte in UTF-8. */
final class MergeText {
    record Hunk(int start, int end, String left, String right) {}
    static List<Hunk> parse(String text) {
        var result = new ArrayList<Hunk>();
        var lines = Pattern.compile("[^\\n]*(?:\\n|$)").matcher(text);
        int start=-1, leftStart=0, leftEnd=0, rightStart=-1, width=0;
        while(lines.find() && !lines.group().isEmpty()) {
            String line=lines.group().replaceFirst("[\\r\\n]+$", "");
            if(line.matches("<{7,}( .*)?")) {
                if(start>=0) throw AppException.bad("Marcadores de conflito aninhados. Resolva na IDE.");
                start=lines.start(); leftStart=lines.end(); rightStart=-1; leftEnd=-1;
                width=(int)line.chars().takeWhile(c->c=='<').count();
            } else if(start>=0 && line.startsWith("|".repeat(width)) && leftEnd<0) {
                leftEnd=lines.start();
            } else if(start>=0 && line.equals("=".repeat(width))) {
                if(rightStart>=0) throw AppException.bad("Marcadores de conflito inválidos.");
                if(leftEnd<0) leftEnd=lines.start();
                rightStart=lines.end();
            } else if(start>=0 && line.matches(">{"+width+"}( .*)?")) {
                if(rightStart<0) throw AppException.bad("Marcadores de conflito incompletos.");
                result.add(new Hunk(start,lines.end(),text.substring(leftStart,leftEnd),text.substring(rightStart,lines.start())));
                start=-1;
            }
        }
        if(start>=0) throw AppException.bad("Marcadores de conflito incompletos.");
        return result;
    }
    static String resolve(String text, List<String> choices) {
        var hunks=parse(text);
        if(hunks.isEmpty() || choices==null || choices.size()!=hunks.size() || choices.stream().anyMatch(c->c==null || !List.of("left","right").contains(c)))
            throw AppException.bad("Selecione esquerda ou direita para cada trecho.");
        var output=new StringBuilder(); int offset=0;
        for(int i=0;i<hunks.size();i++) {
            var h=hunks.get(i); output.append(text,offset,h.start()).append(choices.get(i).equals("left")?h.left():h.right()); offset=h.end();
        }
        return output.append(text.substring(offset)).toString();
    }
}
