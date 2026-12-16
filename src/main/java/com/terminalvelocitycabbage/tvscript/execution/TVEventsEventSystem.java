package com.terminalvelocitycabbage.tvscript.execution;

import com.terminalvelocitycabbage.tvevents.Event;
import com.terminalvelocitycabbage.tvevents.EventBus;
import com.terminalvelocitycabbage.tvscript.ast.Statement;
import com.terminalvelocitycabbage.tvscript.ast.Statement.OnStatement.ListenerParameter;
import com.terminalvelocitycabbage.tvscript.errors.RuntimeError;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;

/**
 * Implementation of the event system using TVEvents.
 */
public class TVEventsEventSystem implements EventSystem {

    private final EventBus eventBus;

    public TVEventsEventSystem() {
        this(new EventBus());
    }

    public TVEventsEventSystem(EventBus eventBus) {
        this.eventBus = eventBus;
        eventBus.setStopOnException(true);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void registerListener(EventDefinition event, Statement.OnStatement stmt, Interpreter interpreter, Environment closure) {
        if (event.statement().isNative()) {
            NativeClass nativeClass = closure.getNativeClass(event.statement().name().lexeme());
            if (nativeClass == null) throw new RuntimeError(stmt.eventName(), "Unknown native class '" + event.statement().name().lexeme() + "'.");
            eventBus.subscribe((Class<? extends Event>) nativeClass.javaClass())
                    .handle((javaEvent, status) -> run(stmt, interpreter, closure, Map.of(nativeField(event), javaEvent)));
        } else {
            eventBus.subscribe(TVScriptEvent.class).handle((scriptEvent, status) -> {
                if (scriptEvent.getName().equals(event.fullName())) run(stmt, interpreter, closure, scriptEvent.getFields());
            });
        }
    }

    // The only field of a native event is the Java event itself
    private static String nativeField(EventDefinition event) {
        return event.statement().fields().getFirst().name().lexeme();
    }

    private static void run(Statement.OnStatement stmt, Interpreter interpreter, Environment closure, Map<String, Object> fields) {
        Environment environment = new Environment(closure);
        for (ListenerParameter parameter : stmt.parameters()) {
            environment.define(parameter.name().lexeme(), interpreter.toScriptValue(fields.get(parameter.name().lexeme())), parameter.type().type(), true);
            if (parameter.filter() != null && !interpreter.isTruthy(null, interpreter.evaluate(parameter.filter(), environment))) return;
        }
        interpreter.executeBlock(stmt.body() instanceof Statement.BlockStatement block ? block.statements() : List.of(stmt.body()), environment);
    }

    @Override
    public void dispatch(EventDefinition event, Map<String, Object> fields) {
        if (event.statement().isNative() && fields.get(nativeField(event)) instanceof Event javaEvent) publish(javaEvent);
        else dispatch(event.fullName(), fields);
    }

    @Override
    public void dispatch(String eventName, Map<String, Object> fields) {
        publish(new TVScriptEvent(eventName, fields));
    }

    private void publish(Event event) {
        try {
            eventBus.publish(event).now().join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) throw cause;
            throw e;
        }
    }
}
