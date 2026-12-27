package com.atsuishio.superbwarfare.client.screens

import com.atsuishio.superbwarfare.api.targeting.ConditionFieldKind
import com.atsuishio.superbwarfare.api.targeting.RuleParamValue
import com.atsuishio.superbwarfare.api.targeting.TargetParamNames
import com.atsuishio.superbwarfare.api.targeting.TargetRuleParams
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.*
import com.atsuishio.superbwarfare.network.message.send.ApplyTurretTargetingMessage
import com.atsuishio.superbwarfare.network.message.send.CloseTurretTargetingMessage
import com.atsuishio.superbwarfare.network.message.send.CopyTurretTargetingMessage
import com.atsuishio.superbwarfare.network.turret.*
import com.atsuishio.superbwarfare.serialization.decodeFromCompoundTag
import com.atsuishio.superbwarfare.serialization.encodeToCompoundTag
import com.atsuishio.superbwarfare.tools.mc
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import com.sighs.apricityui.init.Document
import com.sighs.apricityui.init.Element
import com.sighs.apricityui.screen.ApricityScreen
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.neoforged.api.distmarker.Dist
import net.neoforged.api.distmarker.OnlyIn
import org.lwjgl.glfw.GLFW
import java.util.*

@OnlyIn(Dist.CLIENT)
class TurretTargetingScreen(private val openData: TurretTargetingOpenData) : ApricityScreen(HTML_PATH) {
    val sessionId: UUID get() = this.openData.sessionId

    private val conditionTypes: Map<String, ConditionTypeDto> = this.openData.catalog.associateBy { it.id }
    private val limits: TurretSeekLimits = this.openData.limits
    private val bindings = mutableListOf<ParamBinding>()
    private var draft: TargetingConfig = decodeConfig(this.openData.config as? CompoundTag ?: CompoundTag())
    private var baseline: TargetingConfig = this.draft.deepCopy()
    private var requestId = 0
    private var lastRequestId = 0
    private var pending = false
    private var resetPreview = false
    private var confirmCancel = false
    private var documentGeneration = -1L
    private var statusText = ""
    private var statusError = false
    private var statusSuccess = false
    private var activeGroup = 0
    private var activeTypeId = ""
    private var copyRequestPending = false

    override fun isPauseScreen() = false

    override fun init() {
        super.init()
        syncPage()
    }

    override fun tick() {
        super.tick()
        syncPage()
    }

    override fun render(graphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        syncPage()
        super.render(graphics, mouseX, mouseY, partialTick)
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            requestClose()
            return true
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    override fun onClose() {
        finish()
    }

    fun handleResult(result: TurretTargetingResult) {
        if (result.sessionId != this.sessionId) return
        if (result.requestId != this.lastRequestId) return
        this.pending = false
        when (result.status) {
            TurretTargetingStatus.SUCCESS -> {
                if (this.copyRequestPending) {
                    this.copyRequestPending = false
                    this.pending = false
                    setStatus(
                        tr(if (hasChanges()) "turret_targeting.superbwarfare.copied_draft" else "turret_targeting.superbwarfare.copied"),
                        false,
                        true,
                    )
                    renderFooter()
                    return
                }
                val snapshot = result.snapshot as? CompoundTag
                if (snapshot != null) {
                    this.draft = decodeConfig(snapshot)
                    this.baseline = this.draft.deepCopy()
                }
                this.resetPreview = false
                this.confirmCancel = false
                setStatus(tr("turret_targeting.superbwarfare.applied"), false, true)
                renderAll()
            }

            TurretTargetingStatus.INVALID_FIELD -> {
                setStatus(describeRemoteError(result), true, false)
                renderFooter()
            }

            TurretTargetingStatus.SESSION_EXPIRED -> {
                setStatus(tr("turret_targeting.superbwarfare.session_expired"), true, false)
                renderFooter()
            }

            TurretTargetingStatus.NOT_PERMITTED -> {
                setStatus(tr("turret_targeting.superbwarfare.not_permitted"), true, false)
                renderFooter()
            }

            TurretTargetingStatus.CONFIG_UNAVAILABLE -> {
                setStatus(tr("turret_targeting.superbwarfare.config_unavailable"), true, false)
                renderFooter()
            }
        }
    }

    private fun requestClose() {
        if (!hasChanges() || this.confirmCancel) {
            finish()
            return
        }
        this.confirmCancel = true
        setStatus(tr("turret_targeting.superbwarfare.confirm_discard"), false, false)
        renderFooter()
    }

    private fun finish() {
        sendPacketToServer(CloseTurretTargetingMessage(this.sessionId))
        mc.setScreen(null)
    }

    private fun syncPage() {
        val doc = linkedDocument ?: return
        if (doc.isCurrentGeneration(this.documentGeneration)) return
        this.documentGeneration = doc.refreshGeneration
        bindStatic(doc)
        renderAll(doc)
    }

    private fun bindStatic(doc: Document) {
        doc.getElementById("tt-title")?.textContent = this.openData.towerName
        doc.addEventListener("click", { event ->
            val action = event.composedPath()
                .filterIsInstance<Element>()
                .firstOrNull { it.id != null && it.id in STATIC_ACTIONS }
                ?.id
                ?: return@addEventListener
            if (this.pending && action != "tt-cancel") return@addEventListener
            when (action) {
                "tt-add-group" -> {
                    collectDraft()
                    this.draft.groups.add(mutableListOf())
                    this.activeGroup = this.draft.groups.size - 1
                    renderGroups(doc)
                    renderSummary(doc)
                }

                "tt-add-condition" -> addSelectedCondition(doc)
                "tt-whitelist-enabled" -> {
                    collectDraft()
                    this.draft.whitelistEnabled = !this.draft.whitelistEnabled
                    this.resetPreview = false
                    renderLists(doc)
                }

                "tt-whitelist-add" -> addListEntry(doc, true)
                "tt-blacklist-add" -> addListEntry(doc, false)
                "tt-cancel" -> requestClose()
                "tt-copy" -> copyToTool()
                "tt-reset" -> previewDefaults(doc)
                "tt-apply" -> submit()
            }
        }, true)
        doc.addEventListener("change", { event ->
            val isConditionMenu = event.composedPath()
                .filterIsInstance<Element>()
                .any { it.id == "tt-new-condition" }
            if (!isConditionMenu) return@addEventListener
            val value = doc.getElementById("tt-new-condition")?.getValue()?.trim().orEmpty()
            if (value.isNotEmpty()) this.activeTypeId = value
        }, true)
    }

    private fun addSelectedCondition(doc: Document) {
        collectDraft()
        val select = doc.getElementById("tt-new-condition")
        val selected = select?.getValue()?.trim().orEmpty()
        val typeId = if (selected in this.conditionTypes) {
            selected
        } else if (this.activeTypeId in this.conditionTypes) {
            this.activeTypeId
        } else {
            this.conditionTypes.keys.firstOrNull().orEmpty()
        }
        val type = this.conditionTypes[typeId]
        if (type == null) {
            setStatus(tr("turret_targeting.superbwarfare.invalid"), true, false)
            renderFooter()
            return
        }
        if (this.draft.groups.isEmpty()) this.draft.groups.add(mutableListOf())
        val index = this.activeGroup.coerceIn(0, this.draft.groups.size - 1)
        val group = this.draft.groups[index]
        if (group.size >= MAX_RULES_PER_GROUP) {
            setStatus(tr("turret_targeting.superbwarfare.group_full"), true, false)
            renderFooter()
            return
        }
        group.add(newRule(type))
        this.activeGroup = index
        this.resetPreview = false
        renderGroups(doc)
        renderSummary(doc)
        setStatus(tr("turret_targeting.superbwarfare.list_added"), false, true)
        renderFooter()
    }

    private fun newRule(type: ConditionTypeDto): TargetingRule {
        var params = TargetRuleParams.empty()
        for (field in type.fields) {
            when (field.kind) {
                ConditionFieldKind.NUMBER_RANGE -> {
                    val (min, max) = templateRange(type.id, field)
                    params = params.with(TargetParamNames.MIN, RuleParamValue.Decimal(min))
                    params = params.with(TargetParamNames.MAX, RuleParamValue.Decimal(max))
                }

                ConditionFieldKind.NUMBER, ConditionFieldKind.INTEGER -> {
                    params = params.with(field.name, RuleParamValue.Decimal(field.defaultValue))
                }

                ConditionFieldKind.BOOLEAN -> {
                    params = params.with(field.name, RuleParamValue.Flag(true))
                }

                ConditionFieldKind.ENUM -> {
                    params = params.with(field.name, RuleParamValue.Text(field.options.firstOrNull().orEmpty()))
                }

                ConditionFieldKind.ENTITY_TYPE_ID -> {
                    params = params.with(field.name, RuleParamValue.Text("minecraft:player"))
                }

                ConditionFieldKind.ENTITY_TYPE_TAG -> {
                    params = params.with(field.name, RuleParamValue.Text("#minecraft:raiders"))
                }
            }
        }
        return TargetingRule(type.id, false, params)
    }

    private fun templateRange(typeId: String, field: ConditionFieldDto): Pair<Double, Double> = when (typeId) {
        BuiltinTurretTargetConditions.LOCK_DISTANCE -> this.limits.minSeekRange to this.limits.maxSeekRange
        BuiltinTurretTargetConditions.PITCH -> this.limits.minPitch to this.limits.maxPitch
        else -> field.defaultValue to field.defaultMaxValue
    }

    private fun renderAll(doc: Document) {
        this.bindings.clear()
        renderHeader(doc)
        renderConditionMenu(doc)
        renderGroups(doc)
        renderLists(doc)
        renderPriority(doc)
        renderSummary(doc)
        renderFooter(doc)
    }

    private fun renderAll() {
        val doc = linkedDocument ?: return
        renderAll(doc)
    }

    private fun renderHeader(doc: Document) {
        doc.getElementById("tt-state")?.textContent = if (this.baseline.isDefault()) {
            tr("turret_targeting.superbwarfare.state_default")
        } else {
            tr("turret_targeting.superbwarfare.state_custom")
        }
        doc.getElementById("tt-limits")?.textContent = tr(
            "turret_targeting.superbwarfare.limits",
            format(this.limits.minSeekRange),
            format(this.limits.maxSeekRange),
            format(this.limits.minPitch),
            format(this.limits.maxPitch),
        )
        doc.getElementById("tt-conditions-title")?.textContent = tr("turret_targeting.superbwarfare.conditions_title")
        doc.getElementById("tt-lists-title")?.textContent = tr("turret_targeting.superbwarfare.lists_title")
        doc.getElementById("tt-whitelist-title")?.textContent = tr("turret_targeting.superbwarfare.whitelist")
        doc.getElementById("tt-blacklist-title")?.textContent = tr("turret_targeting.superbwarfare.blacklist")
        doc.getElementById("tt-whitelist-add")?.textContent = tr("turret_targeting.superbwarfare.list_add")
        doc.getElementById("tt-blacklist-add")?.textContent = tr("turret_targeting.superbwarfare.list_add")
        doc.getElementById("tt-add-group")?.textContent = tr("turret_targeting.superbwarfare.add_group")
        doc.getElementById("tt-add-condition")?.textContent = tr("turret_targeting.superbwarfare.add_condition")
        doc.getElementById("tt-priority-title")?.textContent = tr("turret_targeting.superbwarfare.priority_title")
    }

    private fun renderConditionMenu(doc: Document) {
        val select = doc.getElementById("tt-new-condition") ?: return
        if (select.getAttribute("data-tt-built") == "true") return
        select.innerHTML = ""
        val sorted = this.conditionTypes.values.sortedBy { Component.translatable(it.titleKey).string }
        for (type in sorted) {
            val option = doc.createElement("option")
            option.setAttribute("value", type.id)
            option.textContent = Component.translatable(type.titleKey).string
            select.appendChild(option)
        }
        select.setAttribute("data-tt-built", "true")
        this.activeTypeId = sorted.firstOrNull()?.id.orEmpty()
        select.setValue(this.activeTypeId)
    }

    private fun renderGroups(doc: Document) {
        val container = doc.getElementById("tt-groups") ?: return
        container.innerHTML = ""
        this.draft.groups.forEachIndexed { groupIndex, group ->
            if (groupIndex > 0) {
                val separator = doc.createElement("div")
                separator.setAttribute("class", "tt-hint")
                separator.textContent = tr("turret_targeting.superbwarfare.any_group")
                container.appendChild(separator)
            }
            val card = doc.createElement("div")
            card.setAttribute("class", "tt-group")
            val head = doc.createElement("div")
            head.setAttribute("class", "tt-group-head")
            val label = doc.createElement("span")
            label.textContent = tr("turret_targeting.superbwarfare.all_conditions") + " · " + tr(
                "turret_targeting.superbwarfare.group_index", groupIndex + 1
            )
            head.appendChild(label)
            val remove = doc.createElement("button")
            remove.setAttribute("class", "tt-button")
            remove.setAttribute("type", "button")
            remove.textContent = tr("turret_targeting.superbwarfare.remove_group")
            remove.addEventListener("click") {
                if (this.pending) return@addEventListener
                collectDraft()
                if (this.draft.groups.size > 1) this.draft.groups.removeAt(groupIndex)
                else this.draft.groups.clear()
                this.resetPreview = false
                renderGroups(doc)
                renderSummary(doc)
            }
            head.appendChild(remove)
            card.appendChild(head)
            if (group.isEmpty()) {
                val empty = doc.createElement("div")
                empty.setAttribute("class", "tt-hint")
                empty.textContent = tr("turret_targeting.superbwarfare.empty_group")
                card.appendChild(empty)
            }
            for (rule in group) {
                card.appendChild(createRuleRow(doc, group, rule))
            }
            card.addEventListener("click") { this.activeGroup = groupIndex }
            container.appendChild(card)
        }
        val emptyHint = doc.getElementById("tt-empty-groups") ?: return
        emptyHint.textContent = tr("turret_targeting.superbwarfare.no_conditions")
        emptyHint.setInlineStyleProperty("display", if (this.draft.groups.isEmpty()) "block" else "none")
    }

    private fun createRuleRow(doc: Document, group: MutableList<TargetingRule>, rule: TargetingRule): Element {
        val row = doc.createElement("div")
        row.setAttribute("class", "tt-rule")
        val type = this.conditionTypes[rule.type]
        val name = doc.createElement("span")
        name.setAttribute("class", "tt-rule-name")
        name.textContent = type?.let { Component.translatable(it.titleKey).string } ?: rule.type
        row.appendChild(name)
        val description = doc.createElement("span")
        description.setAttribute("class", "tt-rule-desc")
        description.textContent = type?.let { Component.translatable(it.descriptionKey).string }.orEmpty()
        row.appendChild(description)
        val toggle = doc.createElement("button")
        toggle.setAttribute("type", "button")
        toggle.setAttribute("class", "tt-button tt-rule-toggle" + if (rule.negated) " tt-negated" else "")
        toggle.textContent =
            if (rule.negated) tr("turret_targeting.superbwarfare.negated") else tr("turret_targeting.superbwarfare.affirmed")
        toggle.addEventListener("click") {
            if (this.pending) return@addEventListener
            collectDraft()
            rule.negated = !rule.negated
            this.resetPreview = false
            renderGroups(doc)
            renderSummary(doc)
        }
        row.appendChild(toggle)
        val params = doc.createElement("div")
        params.setAttribute("class", "tt-rule-params")
        if (type != null) {
            for (field in type.fields) {
                createFieldControl(doc, params, field, rule)
            }
        }
        row.appendChild(params)
        val remove = doc.createElement("button")
        remove.setAttribute("class", "tt-button tt-rule-remove")
        remove.setAttribute("type", "button")
        remove.textContent = tr("turret_targeting.superbwarfare.remove_rule")
        remove.addEventListener("click") {
            if (this.pending) return@addEventListener
            collectDraft()
            group.remove(rule)
            this.resetPreview = false
            renderGroups(doc)
            renderSummary(doc)
        }
        row.appendChild(remove)
        return row
    }

    private fun createFieldControl(
        doc: Document,
        row: Element,
        field: ConditionFieldDto,
        rule: TargetingRule,
    ) {
        when (field.kind) {
            ConditionFieldKind.NUMBER_RANGE -> {
                addNumberInput(doc, row, field, rule, TargetParamNames.MIN, field.defaultValue)
                addSeparator(doc, row)
                addNumberInput(doc, row, field, rule, TargetParamNames.MAX, field.defaultMaxValue)
                addUnit(doc, row, field)
            }

            ConditionFieldKind.NUMBER, ConditionFieldKind.INTEGER -> {
                addNumberInput(doc, row, field, rule, field.name, field.defaultValue)
                addUnit(doc, row, field)
            }

            ConditionFieldKind.BOOLEAN -> {
                val initial = rule.params.flag(field.name) == true
                val toggle = doc.createElement("button")
                toggle.setAttribute("type", "button")
                toggle.setAttribute("class", "tt-button tt-toggle" + if (initial) "" else " tt-negated")
                toggle.textContent =
                    if (initial) tr("turret_targeting.superbwarfare.flag_on") else tr("turret_targeting.superbwarfare.flag_off")
                toggle.addEventListener("click") {
                    if (this.pending) return@addEventListener
                    collectDraft()
                    val current = rule.params.flag(field.name) == true
                    rule.params = rule.params.with(field.name, RuleParamValue.Flag(!current))
                    this.resetPreview = false
                    renderGroups(doc)
                }
                row.appendChild(toggle)
            }

            ConditionFieldKind.ENUM -> {
                val select = doc.createElement("select")
                select.setAttribute("class", "tt-select")
                for (option in field.options) {
                    val element = doc.createElement("option")
                    element.setAttribute("value", option)
                    element.textContent = option
                    select.appendChild(element)
                }
                select.setValue(rule.params.text(field.name) ?: field.options.firstOrNull().orEmpty())
                row.appendChild(select)
                this.bindings.add(ParamBinding(select, rule, field, field.name, field.kind))
            }

            ConditionFieldKind.ENTITY_TYPE_ID, ConditionFieldKind.ENTITY_TYPE_TAG -> {
                val input = doc.createElement("input")
                input.setAttribute("type", "text")
                input.setAttribute("class", "tt-input tt-text")
                input.setValue(rule.params.text(field.name).orEmpty())
                row.appendChild(input)
                this.bindings.add(ParamBinding(input, rule, field, field.name, field.kind))
            }
        }
    }

    private fun addNumberInput(
        doc: Document,
        row: Element,
        field: ConditionFieldDto,
        rule: TargetingRule,
        name: String,
        fallback: Double,
    ) {
        val input = doc.createElement("input")
        input.setAttribute("type", "text")
        input.setAttribute("class", "tt-input")
        input.setValue(format(rule.params.number(name) ?: fallback))
        row.appendChild(input)
        this.bindings.add(ParamBinding(input, rule, field, name, field.kind))
    }

    private fun addSeparator(doc: Document, row: Element) {
        val separator = doc.createElement("span")
        separator.setAttribute("class", "tt-hint")
        separator.textContent = "…"
        row.appendChild(separator)
    }

    private fun addUnit(doc: Document, row: Element, field: ConditionFieldDto) {
        if (field.unitTranslationKey.isBlank()) return
        val unit = doc.createElement("span")
        unit.setAttribute("class", "tt-hint")
        unit.textContent = Component.translatable(field.unitTranslationKey).string
        row.appendChild(unit)
    }

    private fun collectDraft() {
        for (binding in this.bindings) {
            val raw = binding.element.getValue().trim()
            when (binding.kind) {
                ConditionFieldKind.NUMBER_RANGE, ConditionFieldKind.NUMBER, ConditionFieldKind.INTEGER -> {
                    val parsed = raw.toDoubleOrNull()
                    if (parsed != null && parsed.isFinite()) {
                        binding.rule.params = binding.rule.params.with(binding.name, RuleParamValue.Decimal(parsed))
                    }
                }

                ConditionFieldKind.ENUM -> {
                    if (raw.isNotEmpty()) {
                        binding.rule.params = binding.rule.params.with(binding.name, RuleParamValue.Text(raw))
                    }
                }

                ConditionFieldKind.ENTITY_TYPE_ID, ConditionFieldKind.ENTITY_TYPE_TAG -> {
                    binding.rule.params = binding.rule.params.with(binding.name, RuleParamValue.Text(raw))
                }

                else -> Unit
            }
        }
    }

    private fun renderLists(doc: Document) {
        val toggle = doc.getElementById("tt-whitelist-enabled")
        toggle?.textContent = if (this.draft.whitelistEnabled) {
            tr("turret_targeting.superbwarfare.whitelist_on")
        } else {
            tr("turret_targeting.superbwarfare.whitelist_off")
        }
        toggle?.setAttribute(
            "class",
            "tt-button tt-whitelist-toggle" + if (this.draft.whitelistEnabled) " tt-primary" else ""
        )
        renderListEntries(doc, "tt-whitelist", this.draft.whitelist)
        renderListEntries(doc, "tt-blacklist", this.draft.blacklist)
        doc.getElementById("tt-list-hint")?.textContent =
            if (this.draft.whitelistEnabled && this.draft.whitelist.isEmpty()) {
                tr("turret_targeting.superbwarfare.whitelist_empty")
            } else {
                tr("turret_targeting.superbwarfare.list_hint")
            }
    }

    private fun renderListEntries(doc: Document, id: String, entries: MutableList<String>) {
        val container = doc.getElementById(id) ?: return
        container.innerHTML = ""
        for (entry in entries) {
            val chip = doc.createElement("div")
            chip.setAttribute("class", "tt-list-entry" + if (entry.startsWith("#")) " tt-tag" else "")
            val text = doc.createElement("span")
            text.textContent = entry
            chip.appendChild(text)
            val remove = doc.createElement("button")
            remove.setAttribute("type", "button")
            remove.setAttribute("class", "tt-list-remove")
            remove.textContent = "×"
            remove.addEventListener("click") {
                if (this.pending) return@addEventListener
                entries.remove(entry)
                this.resetPreview = false
                renderLists(doc)
            }
            chip.appendChild(remove)
            container.appendChild(chip)
        }
    }

    private fun addListEntry(doc: Document, whitelist: Boolean) {
        if (this.pending) return
        val inputId = if (whitelist) "tt-whitelist-input" else "tt-blacklist-input"
        val input = doc.getElementById(inputId) ?: return
        val entries = if (whitelist) this.draft.whitelist else this.draft.blacklist
        var changed = false
        for (entry in TargetingValidation.splitListEntries(input.getValue())) {
            val normalized = TargetingValidation.normalizeListEntry(entry)
            if (normalized in entries) continue
            if (entries.size >= MAX_LIST_ENTRIES) break
            entries.add(normalized)
            changed = true
        }
        if (!changed) return
        input.setValue("")
        this.resetPreview = false
        renderLists(doc)
        setStatus(tr("turret_targeting.superbwarfare.list_added"), false, true)
        renderFooter()
    }

    private fun renderPriority(doc: Document) {
        val select = doc.getElementById("tt-priority-select") ?: return
        if (select.getAttribute("data-tt-built") != "true") {
            select.innerHTML = ""
            for (priority in TargetingPriority.entries) {
                val option = doc.createElement("option")
                option.setAttribute("value", priority.name.lowercase())
                option.textContent = tr("turret_targeting.superbwarfare.priority." + priority.name.lowercase())
                select.appendChild(option)
            }
            select.setAttribute("data-tt-built", "true")
        }
        select.setValue(this.draft.priority.name.lowercase())
        doc.getElementById("tt-priority-hint")?.textContent = when {
            this.draft.priority.usesHealth -> tr("turret_targeting.superbwarfare.priority_health_hint")
            this.draft.priority == TargetingPriority.LEGACY_THREAT -> tr("turret_targeting.superbwarfare.priority_threat_hint")
            else -> tr("turret_targeting.superbwarfare.priority_distance_hint")
        }
    }

    private fun renderSummary(doc: Document) {
        val summary = doc.getElementById("tt-summary") ?: return
        if (this.draft.groups.isEmpty()) {
            summary.textContent = tr("turret_targeting.superbwarfare.summary_all")
            return
        }
        summary.textContent =
            this.draft.groups.joinToString(" " + tr("turret_targeting.superbwarfare.or") + " ") { group ->
                group.joinToString(" " + tr("turret_targeting.superbwarfare.and") + " ") { rule ->
                    val title =
                        this.conditionTypes[rule.type]?.let { Component.translatable(it.titleKey).string } ?: rule.type
                    if (rule.negated) tr("turret_targeting.superbwarfare.not") + " " + title else title
                }
            }
    }

    private fun renderFooter() {
        val doc = linkedDocument ?: return
        renderFooter(doc)
    }

    private fun renderFooter(doc: Document) {
        doc.getElementById("tt-cancel")?.textContent =
            if (this.confirmCancel) tr("turret_targeting.superbwarfare.confirm_cancel") else tr("turret_targeting.superbwarfare.cancel")
        doc.getElementById("tt-copy")?.textContent = tr("turret_targeting.superbwarfare.copy")
        doc.getElementById("tt-reset")?.textContent =
            if (this.resetPreview) tr("turret_targeting.superbwarfare.reset_preview") else tr("turret_targeting.superbwarfare.reset")
        doc.getElementById("tt-apply")?.textContent = tr("turret_targeting.superbwarfare.apply")
        val status = doc.getElementById("tt-status")
        status?.textContent = this.statusText
        status?.setAttribute(
            "class",
            "tt-status" + if (this.statusError) " tt-error" else if (this.statusSuccess) " tt-success" else ""
        )
        doc.getElementById("tt-apply")?.isDisabled = this.pending
        doc.getElementById("tt-copy")?.isDisabled = this.pending
        doc.getElementById("tt-reset")?.isDisabled = this.pending
    }

    private fun previewDefaults(doc: Document) {
        if (this.pending) return
        if (!this.resetPreview) {
            this.resetPreview = true
            this.draft = TargetingConfig.defaults()
            this.confirmCancel = false
            this.activeGroup = 0
            setStatus(tr("turret_targeting.superbwarfare.reset_hint"), false, false)
            renderAll(doc)
            return
        }
        submit()
    }

    private fun copyToTool() {
        if (this.pending) return
        collectDraft()
        val id = ++this.requestId
        this.lastRequestId = id
        this.pending = true
        this.copyRequestPending = true
        setStatus(tr("turret_targeting.superbwarfare.waiting"), false, false)
        sendPacketToServer(CopyTurretTargetingMessage(this.sessionId, id))
        renderFooter()
    }

    private fun submit() {
        if (this.pending) return
        collectDraft()
        syncPriority()
        if (!this.resetPreview) {
            val errors = mutableListOf<TargetingError>()
            TargetingValidation.validateGroups(this.draft, errors)
            if (errors.isNotEmpty()) {
                setStatus(describeError(errors.first()), true, false)
                renderFooter()
                return
            }
        }
        val id = ++this.requestId
        this.lastRequestId = id
        this.pending = true
        this.copyRequestPending = false
        setStatus(tr("turret_targeting.superbwarfare.waiting"), false, false)
        if (this.resetPreview) {
            sendPacketToServer(ApplyTurretTargetingMessage(this.sessionId, id, true, null))
        } else {
            val tag = encodeToCompoundTag(TargetingConfig.serializer(), this.draft)
            sendPacketToServer(ApplyTurretTargetingMessage(this.sessionId, id, false, tag))
        }
        renderFooter()
    }

    private fun syncPriority() {
        val value = linkedDocument?.getElementById("tt-priority-select")?.getValue() ?: return
        val parsed = TargetingPriority.entries.firstOrNull { it.name.lowercase() == value.lowercase() } ?: return
        if (this.draft.priority != parsed) {
            this.draft.priority = parsed
            this.resetPreview = false
        }
    }

    private fun describeRemoteError(result: TurretTargetingResult): String {
        val key = "turret_targeting.superbwarfare.error." + result.errorKey
        val text = Component.translatable(key).string
        val base = if (text == key) tr("turret_targeting.superbwarfare.invalid") else text
        return if (result.fieldPath.isBlank()) base else base + " (" + result.fieldPath + ")"
    }

    private fun describeError(error: TargetingError): String {
        val key = "turret_targeting.superbwarfare.error." + error.key
        val text = Component.translatable(key).string
        val base = if (text == key) tr("turret_targeting.superbwarfare.invalid") else text
        return base + " (" + error.path + ")"
    }

    private fun setStatus(text: String, error: Boolean, success: Boolean) {
        this.statusText = text
        this.statusError = error
        this.statusSuccess = success && !error
    }

    private fun hasChanges(): Boolean = this.draft != this.baseline

    private fun tr(key: String, vararg args: Any): String = Component.translatable(key, *args).string

    private fun format(value: Double): String {
        val rounded = Math.round(value * 100.0) / 100.0
        return if (rounded == Math.floor(rounded)) rounded.toLong().toString() else rounded.toString()
    }

    private class ParamBinding(
        val element: Element,
        val rule: TargetingRule,
        val field: ConditionFieldDto,
        val name: String,
        val kind: ConditionFieldKind,
    )

    companion object {
        private const val HTML_PATH = "superbwarfare/screens/turret_targeting.html"
        private const val MAX_RULES_PER_GROUP = 8
        private const val MAX_LIST_ENTRIES = 128

        private val STATIC_ACTIONS = setOf(
            "tt-add-group",
            "tt-add-condition",
            "tt-whitelist-enabled",
            "tt-whitelist-add",
            "tt-blacklist-add",
            "tt-cancel",
            "tt-copy",
            "tt-reset",
            "tt-apply",
        )

        @JvmStatic
        fun decodeConfig(tag: CompoundTag): TargetingConfig = if (tag.isEmpty) {
            TargetingConfig.defaults()
        } else {
            try {
                decodeFromCompoundTag(TargetingConfig.serializer(), tag)
            } catch (_: Throwable) {
                TargetingConfig.defaults()
            }
        }
    }
}
