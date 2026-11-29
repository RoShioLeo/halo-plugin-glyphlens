// SPDX-License-Identifier: MIT
package cloud.lemonslice.glyph;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Server counterpart of web/engine.js: original graphemes are examined once. */
final class GlyphConversionEngine {
    private static final Pattern GRAPHEMES=Pattern.compile("\\X");
    private static final int MAX_OUTPUT=1_048_576;
    private static final class Node {
        final Map<String,Node> next=new LinkedHashMap<>();
        final Map<String,Integer> outputs=new LinkedHashMap<>();
        Node right;
    }
    private final Map<String,List<String>> dictionary;
    private final Map<String,Node> contexts=new LinkedHashMap<>();
    GlyphConversionEngine(Map<String,List<String>> dictionary,List<LexiconStore.PublicRule> rules){
        this.dictionary=Map.copyOf(dictionary);
        for(var rule:rules){
            if(!scalar(rule.character())||!scalar(rule.candidate()))continue;
            var allowed=dictionary.get(rule.character());if(allowed==null||allowed.size()<2||!allowed.contains(rule.candidate()))continue;
            var root=contexts.computeIfAbsent(rule.character(),ignored->new Node());
            for(String word:rule.contexts()){
                var letters=word.codePoints().mapToObj(cp->new String(Character.toChars(cp))).toList();
                if(letters.size()<2||letters.size()>64)continue;
                for(int anchor=0;anchor<letters.size();anchor++)if(letters.get(anchor).equals(rule.candidate())){
                    var left=root;
                    for(int at=anchor-1;at>=0;at--)left=left.next.computeIfAbsent(letters.get(at),ignored->new Node());
                    if(left.right==null)left.right=new Node();var right=left.right;
                    for(int at=anchor+1;at<letters.size();at++)right=right.next.computeIfAbsent(letters.get(at),ignored->new Node());
                    right.outputs.put(rule.candidate(),letters.size());
                }
            }
        }
    }
    private static boolean scalar(String value){return value!=null&&value.codePointCount(0,value.length())==1&&!(value.codePointAt(0)>=0xD800&&value.codePointAt(0)<=0xDFFF);}
    private static List<Node> advance(List<Node> states,List<String> values){
        var next=new LinkedHashSet<Node>();for(var state:states)for(String value:values){var child=state.next.get(value);if(child!=null)next.add(child);}return List.copyOf(next);
    }
    private List<String> variants(List<String> characters,List<List<String>> candidates,List<List<String>> cache,int at){
        var found=cache.get(at);if(found!=null)return found;
        if(!scalar(characters.get(at)))found=List.of();
        else{var values=new LinkedHashSet<String>();values.add(characters.get(at));values.addAll(candidates.get(at));found=List.copyOf(values);}
        cache.set(at,found);return found;
    }
    String convert(String input,String mode){
        var characters=GRAPHEMES.matcher(input).results().map(match->match.group()).toList();
        var candidates=new ArrayList<List<String>>(characters.size());
        for(String c:characters)candidates.add(scalar(c)?dictionary.getOrDefault(c,List.of(c)):List.of(c));
        var cache=new ArrayList<List<String>>(Collections.nCopies(characters.size(),null));var output=new StringBuilder();
        for(int position=0;position<characters.size();position++){
            var values=candidates.get(position);var root=contexts.get(characters.get(position));
            if(root!=null&&values.size()>1){
                int longest=0;var selected=new LinkedHashSet<String>();List<Node> leftStates=List.of(root);
                for(int distance=0;!leftStates.isEmpty();distance++){
                    for(var left:leftStates)if(left.right!=null){
                        List<Node> rightStates=List.of(left.right);
                        for(int offset=position+1;!rightStates.isEmpty();offset++){
                            for(var state:rightStates)for(var choice:state.outputs.entrySet())if(values.contains(choice.getKey())){
                                if(choice.getValue()>longest){longest=choice.getValue();selected.clear();selected.add(choice.getKey());}
                                else if(choice.getValue()==longest)selected.add(choice.getKey());
                            }
                            if(offset>=characters.size()||rightStates.stream().allMatch(state->state.next.isEmpty()))break;
                            rightStates=advance(rightStates,variants(characters,candidates,cache,offset));
                        }
                    }
                    int offset=position-distance-1;if(offset<0||leftStates.stream().allMatch(state->state.next.isEmpty()))break;
                    leftStates=advance(leftStates,variants(characters,candidates,cache,offset));
                }
                if(selected.size()==1)values=List.of(selected.iterator().next());
            }
            output.append(mode.equals("one2many")&&values.size()>1?"【"+String.join("|",values)+"】":values.getFirst());
            if(output.length()>MAX_OUTPUT)throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,"转换结果过长，请缩短文本");
        }
        return output.toString();
    }
}
