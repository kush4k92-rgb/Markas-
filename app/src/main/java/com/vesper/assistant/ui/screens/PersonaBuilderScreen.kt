package com.vesper.assistant.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vesper.assistant.R
import com.vesper.assistant.core.personas.CustomPersonaRecord
import com.vesper.assistant.core.personas.PersonaManager
import com.vesper.assistant.core.personas.PersonaTone
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.CyanGlowWash
import com.vesper.assistant.ui.theme.DeleteRed
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder
import com.vesper.assistant.ui.theme.SlateSurface
import com.vesper.assistant.ui.theme.SlateSurfaceAlt

@Composable
fun PersonaBuilderScreen(
    customPersonas: List<CustomPersonaRecord>,
    onSavePersona: (id: String?, name: String, roleTitle: String, tone: PersonaTone, instructions: String) -> Unit,
    onDeletePersona: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    var editingId by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var roleTitle by remember { mutableStateOf("") }
    var selectedTone by remember { mutableStateOf(PersonaTone.CALM) }
    var instructions by remember { mutableStateOf("") }

    val resetForm = {
        editingId = null
        name = ""
        roleTitle = ""
        selectedTone = PersonaTone.CALM
        instructions = ""
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(NavyBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("persona_builder_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = CrispWhite
                )
            }
            Text(
                text = stringResource(R.string.persona_builder_title),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 20.sp
                ),
                color = CrispWhite
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Create / Edit Form
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = SlateSurface,
                border = BorderStroke(1.dp, SlateBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (editingId == null) stringResource(R.string.persona_create_title) else stringResource(R.string.persona_edit_title),
                            color = CrispWhite,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (editingId != null) {
                            TextButton(onClick = resetForm) {
                                Text(stringResource(R.string.action_cancel), color = CoolGrey, fontSize = 12.sp)
                            }
                        }
                    }

                    val fieldColors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = SlateSurfaceAlt,
                        unfocusedContainerColor = SlateSurfaceAlt,
                        focusedBorderColor = NeonCyan,
                        unfocusedBorderColor = SlateBorder,
                        focusedTextColor = CrispWhite,
                        unfocusedTextColor = CrispWhite,
                        cursorColor = NeonCyan
                    )

                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.persona_name_label), color = CoolGrey, fontSize = 12.sp) },
                        colors = fieldColors,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("persona_name_input")
                    )

                    OutlinedTextField(
                        value = roleTitle,
                        onValueChange = { roleTitle = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.persona_role_label), color = CoolGrey, fontSize = 12.sp) },
                        colors = fieldColors,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("persona_role_input")
                    )

                    Text(
                        text = stringResource(R.string.persona_tone_label),
                        color = CoolGrey,
                        fontSize = 12.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PersonaTone.entries.forEach { tone ->
                            val active = tone == selectedTone
                            Surface(
                                onClick = { selectedTone = tone },
                                shape = RoundedCornerShape(10.dp),
                                color = if (active) CyanGlowWash else SlateSurfaceAlt,
                                border = BorderStroke(1.dp, if (active) NeonCyan else SlateBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                                    Text(
                                        text = tone.label,
                                        color = if (active) NeonCyan else CoolGrey,
                                        fontSize = 11.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = instructions,
                        onValueChange = { instructions = it },
                        minLines = 2,
                        maxLines = 4,
                        label = { Text(stringResource(R.string.persona_instructions_label), color = CoolGrey, fontSize = 12.sp) },
                        colors = fieldColors,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("persona_instructions_input")
                    )

                    Button(
                        onClick = {
                            if (name.isNotBlank() && instructions.trim().length >= 5) {
                                onSavePersona(editingId, name, roleTitle, selectedTone, instructions)
                                resetForm()
                            }
                        },
                        enabled = name.isNotBlank() && instructions.trim().length >= 5,
                        colors = ButtonDefaults.buttonColors(containerColor = NeonCyan, contentColor = NavyBackground),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .testTag("persona_save_button")
                    ) {
                        Text(
                            text = if (editingId == null) "Save Persona" else "Update Persona",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            if (customPersonas.isNotEmpty()) {
                Text("Custom Personas", color = CrispWhite, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                customPersonas.forEach { persona ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = SlateSurface,
                        border = BorderStroke(1.dp, SlateBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = persona.name,
                                        color = CrispWhite,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(CyanGlowWash)
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(persona.tone.label, color = NeonCyan, fontSize = 9.5.sp)
                                    }
                                }
                                Text(
                                    text = persona.roleTitle,
                                    color = CoolGrey,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = {
                                    editingId = persona.id
                                    name = persona.name
                                    roleTitle = persona.roleTitle
                                    selectedTone = persona.tone
                                    instructions = persona.instructions
                                }
                            ) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Edit persona", tint = CoolGrey, modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { onDeletePersona(persona.id) }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete persona", tint = DeleteRed, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }

            Text("Built-in Personas", color = CrispWhite, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            PersonaManager.personas.forEach { persona ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = SlateSurfaceAlt,
                    border = BorderStroke(1.dp, SlateBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(persona.title, color = CrispWhite, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(stringResource(R.string.persona_built_in_badge), color = CoolGrey, fontSize = 10.sp)
                        }
                        Text(
                            text = persona.domainInstruction,
                            color = CoolGrey,
                            fontSize = 11.5.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
