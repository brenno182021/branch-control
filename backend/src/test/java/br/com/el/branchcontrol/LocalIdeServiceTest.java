package br.com.el.branchcontrol;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class LocalIdeServiceTest {
    @TempDir Path root;
    IdeProperties properties(boolean enabled) throws Exception {
        Path bin=Files.createDirectories(root.resolve("Program Files & tools"));
        for(String name:List.of("Code.exe","idea64.exe","eclipse.exe"))
            if(!Files.exists(bin.resolve(name)))Files.createFile(bin.resolve(name));
        Path workspace=Files.createDirectories(root.resolve("existing eclipse"));
        return new IdeProperties(enabled,bin.resolve("Code.exe").toString(),bin.resolve("idea64.exe").toString(),
                bin.resolve("eclipse.exe").toString(),workspace.toString());
    }
    RunService.ConflictContext context() throws Exception {
        Path repo=Files.createDirectories(root.resolve("repo & spaces"));
        Path file=repo.resolve("conflict !.txt");Files.writeString(file,"conflict");
        return new RunService.ConflictContext(repo.toRealPath(),file.toRealPath());
    }
    @Test void launchesOnlyConfiguredNativeIdesWithSeparateFixedArguments() throws Exception {
        var commands=new ArrayList<List<String>>();var directories=new ArrayList<Path>();
        var launcher=new IdeLauncher(()->true,(command,directory)->{commands.add(command);directories.add(directory);});
        var props=properties(true);var service=new LocalIdeService(props,launcher);var context=context();
        assertEquals(List.of("intellij","eclipse","vscode"),service.options(context).ides().stream().map(LocalIdeService.Ide::id).toList());
        service.open("intellij",context);service.open("vscode",context);service.open("eclipse",context);
        assertEquals(List.of(Path.of(props.intellijPath()).toRealPath().toString(),context.repository().toString()),commands.get(0));
        assertEquals(List.of(Path.of(props.vscodePath()).toRealPath().toString(),"--reuse-window",context.repository().toString(),"--goto",context.file().toString()),commands.get(1));
        assertEquals(List.of(Path.of(props.eclipsePath()).toRealPath().toString(),"-data",Path.of(props.eclipseWorkspace()).toRealPath().toString(),"--launcher.openFile",context.file().toString()),commands.get(2));
        assertTrue(directories.stream().allMatch(context.repository()::equals));
        assertThrows(AppException.class,()->service.open("cmd.exe",context));
        assertEquals(3,commands.size());
    }
    @Test void disabledMissingInvalidExecutablesAndNonInteractiveSessionsNeverLaunch() throws Exception {
        var calls=new AtomicInteger();var launcher=new IdeLauncher(()->true,(command,directory)->calls.incrementAndGet());
        var context=context();var off=new LocalIdeService(properties(false),launcher);
        assertFalse(off.options(context).available());assertThrows(AppException.class,()->off.open("vscode",context));
        var headless=new LocalIdeService(properties(true),new IdeLauncher(()->false,(c,d)->calls.incrementAndGet()));
        assertFalse(headless.options(context).available());assertThrows(AppException.class,()->headless.open("vscode",context));
        Path bat=Files.writeString(root.resolve("code.cmd"),"fake");
        var invalid=new LocalIdeService(new IdeProperties(true,bat.toString(),"relative/idea64.exe",root.resolve("absent/eclipse.exe").toString(),""),launcher);
        assertFalse(invalid.options(context).available());
        assertThrows(AppException.class,()->invalid.open("vscode",context));assertEquals(0,calls.get());
        assertFalse(IdeLauncher.interactiveWindows("Linux","Console"));
        assertFalse(IdeLauncher.interactiveWindows("Windows 11","Services"));
        assertFalse(IdeLauncher.interactiveWindows("Windows Server",null));
        assertTrue(IdeLauncher.interactiveWindows("Windows 11","Console"));
        assertTrue(IdeLauncher.interactiveWindows("Windows Server","RDP-Tcp#2"));
    }
    @Test void eclipseWithoutExistingConflictFileOrInvalidWorkspaceIsHidden() throws Exception {
        var service=new LocalIdeService(properties(true),new IdeLauncher(()->true,(c,d)->{}));
        var context=context();
        assertEquals(2,service.options(new RunService.ConflictContext(context.repository(),null)).ides().size());
        var props=properties(true);
        service=new LocalIdeService(new IdeProperties(true,props.vscodePath(),props.intellijPath(),props.eclipsePath(),root.resolve("not-created").toString()),new IdeLauncher(()->true,(c,d)->{}));
        assertEquals(2,service.options(context).ides().size());assertFalse(Files.exists(root.resolve("not-created")));
    }
    @Test void launchFailureIsReportedWithoutLeakingExecutableDetails() throws Exception {
        var service=new LocalIdeService(properties(true),new IdeLauncher(()->true,(command,directory)->{
            throw new java.io.IOException("private executable details");
        }));
        var context=context();
        var error=assertThrows(AppException.class,()->service.open("vscode",context));
        assertEquals(422,error.status());assertFalse(error.getMessage().contains("private executable details"));
    }
    @Test void directLocalGateRejectsRemotePeerHostAndAnyForwardingHeaders() {
        var gate=new LocalIdeController.LocalRequest(new NetworkPolicy(8087));
        var request=new MockHttpServletRequest();request.setRemoteAddr("127.0.0.1");request.setServerName("localhost");
        assertTrue(gate.allowed(request));
        request.setRemoteAddr("192.168.1.50");assertFalse(gate.allowed(request));
        request.addHeader("X-Forwarded-For","127.0.0.1");assertFalse(gate.allowed(request));
        request.setRemoteAddr("127.0.0.1");assertFalse(gate.allowed(request));request.removeHeader("X-Forwarded-For");
        request.setServerName("100.64.4.4");assertFalse(gate.allowed(request));request.setServerName("localhost");
        for(String header:List.of("Forwarded","X-Forwarded-Host","X-Forwarded-Proto","X-Forwarded-Port","X-Forwarded-Prefix")) {
            request.addHeader(header,"anything");assertFalse(gate.allowed(request));request.removeHeader(header);
        }
        request.setRemoteAddr("::1");request.setServerName("[::1]");assertTrue(gate.allowed(request));
    }
}
