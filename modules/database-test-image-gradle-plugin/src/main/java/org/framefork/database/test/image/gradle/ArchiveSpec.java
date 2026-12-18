package org.framefork.database.test.image.gradle;

import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import org.gradle.api.Action;
import org.gradle.api.model.ObjectFactory;

/** {@code archive { }} of an image: rules that move applied migrations into archive folders, in the order they are written. */
public class ArchiveSpec
{

    private final ObjectFactory objects;
    private final List<ArchiveRuleSpec> rules = new ArrayList<>();

    @Inject
    public ArchiveSpec(ObjectFactory objects)
    {
        this.objects = objects;
    }

    public void rule(Action<? super ArchiveRuleSpec> action)
    {
        ArchiveRuleSpec rule = objects.newInstance(ArchiveRuleSpec.class);
        action.execute(rule);
        rules.add(rule);
    }

    List<ArchiveRuleSpec> rules()
    {
        return List.copyOf(rules);
    }
}
