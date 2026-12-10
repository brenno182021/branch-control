package br.com.el.branchcontrol;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class MergeTextTest {
    @Test void mixedChoicesPreserveAutomaticMergeAndCrLf() {
        String text="before\r\n<<<<<<< HEAD\r\nleft\r\n=======\r\nright\r\n>>>>>>> source\r\nauto merged\r\n<<<<<<< HEAD\r\na\r\n=======\r\nb\r\n>>>>>>> source\r\nafter";
        assertEquals("before\r\nleft\r\nauto merged\r\nb\r\nafter",MergeText.resolve(text,List.of("left","right")));
    }
    @Test void diff3AndEmptySide() {
        String text="<<<<<<< HEAD\n||||||| base\nold\n=======\nnew\n>>>>>>> source\n";
        assertEquals("",MergeText.resolve(text,List.of("left")));
        assertEquals("new\n",MergeText.resolve(text,List.of("right")));
    }
    @Test void rejectsMissingChoicesAndMalformedMarkers() {
        assertThrows(AppException.class,()->MergeText.resolve("plain",List.of()));
        assertThrows(AppException.class,()->MergeText.parse("<<<<<<< HEAD\nx\n"));
        assertThrows(AppException.class,()->MergeText.resolve("<<<<<<< HEAD\nx\n=======\ny\n>>>>>>> source\n",List.of("both")));
    }
}
