extends Node3D

const PLATE_SIZE: float = 24.0
const CONTACT_HEIGHT: float = 0.17
const MAX_HAND_DELTA: float = 0.34
const MAX_PUSH_PER_FRAME: float = 0.22
const MAX_SPEED: float = 6.5
const GRAVITY: float = 9.8
const HORIZONTAL_DRAG: float = 3.0

@onready var xr_origin: XROrigin3D = $XROrigin3D
@onready var head: XRCamera3D = $XROrigin3D/XRCamera3D
@onready var left_hand: XRController3D = $XROrigin3D/LeftHand
@onready var right_hand: XRController3D = $XROrigin3D/RightHand

var _last_local_positions: Dictionary = {}
var _last_global_positions: Dictionary = {}
var _velocity: Vector3 = Vector3.ZERO
var _left_arm: MeshInstance3D
var _right_arm: MeshInstance3D
var _xr_ready: bool = false


func _ready() -> void:
	_build_world()
	_make_hand_visual(left_hand, Color(0.35, 0.92, 0.64))
	_make_hand_visual(right_hand, Color(1.0, 0.54, 0.25))
	_left_arm = _make_arm(Color(0.22, 0.75, 0.52))
	_right_arm = _make_arm(Color(0.94, 0.38, 0.20))

	var xr_interface: XRInterface = XRServer.find_interface("OpenXR")
	if xr_interface != null:
		if not xr_interface.is_initialized():
			xr_interface.initialize()
		if xr_interface.is_initialized():
			get_viewport().use_xr = true
			_xr_ready = true

	if not _xr_ready:
		push_warning("OpenXR is not active. This prototype is intended to run inside a Quest headset.")


func _physics_process(delta: float) -> void:
	var total_push: Vector3 = Vector3.ZERO
	var planted_hands: int = 0

	for hand: XRController3D in [left_hand, right_hand]:
		var key: int = hand.get_instance_id()

		if not hand.get_is_active():
			_last_local_positions.erase(key)
			_last_global_positions.erase(key)
			continue

		var local_pos: Vector3 = hand.position
		var world_pos: Vector3 = hand.global_position

		if _last_local_positions.has(key) and _last_global_positions.has(key):
			var previous_local: Vector3 = _last_local_positions[key]
			var previous_world: Vector3 = _last_global_positions[key]
			var hand_delta: Vector3 = local_pos - previous_local

			# A hand near the floor acts like a planted palm. Moving it backward
			# transfers the opposite movement to the player origin.
			if world_pos.y <= CONTACT_HEIGHT and previous_world.y <= CONTACT_HEIGHT + 0.36:
				if hand_delta.length() <= MAX_HAND_DELTA:
					total_push += -hand_delta
					planted_hands += 1

		_last_local_positions[key] = local_pos
		_last_global_positions[key] = world_pos

	if planted_hands > 0:
		var push: Vector3 = (total_push / float(planted_hands)).limit_length(MAX_PUSH_PER_FRAME)
		xr_origin.position += push
		_velocity = (push / maxf(delta, 0.001)).limit_length(MAX_SPEED)
		if xr_origin.position.y < 0.0:
			xr_origin.position.y = 0.0
			_velocity.y = maxf(_velocity.y, 0.0)
	else:
		_velocity.x = move_toward(_velocity.x, 0.0, HORIZONTAL_DRAG * delta)
		_velocity.z = move_toward(_velocity.z, 0.0, HORIZONTAL_DRAG * delta)

		if xr_origin.position.y > 0.01 or _velocity.y > 0.0:
			_velocity.y -= GRAVITY * delta
		else:
			_velocity.y = 0.0

		xr_origin.position += _velocity * delta
		if xr_origin.position.y < 0.0:
			xr_origin.position.y = 0.0
			_velocity.y = 0.0

	_update_arm(_left_arm, left_hand, -1.0)
	_update_arm(_right_arm, right_hand, 1.0)

	# Simple safety reset while this prototype is only a flat practice plate.
	if xr_origin.position.y < -8.0 or absf(xr_origin.position.x) > PLATE_SIZE or absf(xr_origin.position.z) > PLATE_SIZE:
		xr_origin.position = Vector3.ZERO
		_velocity = Vector3.ZERO
		_last_local_positions.clear()
		_last_global_positions.clear()


func _build_world() -> void:
	var world_environment := WorldEnvironment.new()
	var environment := Environment.new()
	environment.background_mode = Environment.BG_COLOR
	environment.background_color = Color(0.055, 0.075, 0.09)
	environment.ambient_light_source = Environment.AMBIENT_SOURCE_COLOR
	environment.ambient_light_color = Color(0.68, 0.77, 0.76)
	environment.ambient_light_energy = 0.8
	world_environment.environment = environment
	add_child(world_environment)

	var sunlight := DirectionalLight3D.new()
	sunlight.rotation_degrees = Vector3(-52.0, -28.0, 0.0)
	sunlight.light_energy = 1.1
	sunlight.shadow_enabled = false
	add_child(sunlight)

	var floor_material := _material(Color(0.19, 0.29, 0.27), 0.92)
	var grid_material := _material(Color(0.11, 0.19, 0.18), 0.95)
	var edge_material := _material(Color(0.95, 0.32, 0.16), 0.7)

	var plate := StaticBody3D.new()
	plate.name = "Baseplate"
	add_child(plate)

	var floor_mesh := BoxMesh.new()
	floor_mesh.size = Vector3(PLATE_SIZE, 0.24, PLATE_SIZE)
	var floor_visual := MeshInstance3D.new()
	floor_visual.name = "FloorVisual"
	floor_visual.mesh = floor_mesh
	floor_visual.material_override = floor_material
	floor_visual.position.y = -0.12
	plate.add_child(floor_visual)

	var floor_shape := BoxShape3D.new()
	floor_shape.size = floor_mesh.size
	var collision := CollisionShape3D.new()
	collision.shape = floor_shape
	collision.position.y = -0.12
	plate.add_child(collision)

	# Square guide lines make the otherwise empty platform easy to read.
	for i: int in range(-11, 12):
		_add_box(Vector3(22.0, 0.008, 0.012), Vector3(0.0, 0.006, float(i)), grid_material)
		_add_box(Vector3(0.012, 0.008, 22.0), Vector3(float(i), 0.006, 0.0), grid_material)

	# Bright edge strips mark the edge of the test area.
	_add_box(Vector3(PLATE_SIZE, 0.025, 0.07), Vector3(0.0, 0.014, -11.96), edge_material)
	_add_box(Vector3(PLATE_SIZE, 0.025, 0.07), Vector3(0.0, 0.014, 11.96), edge_material)
	_add_box(Vector3(0.07, 0.025, PLATE_SIZE), Vector3(-11.96, 0.014, 0.0), edge_material)
	_add_box(Vector3(0.07, 0.025, PLATE_SIZE), Vector3(11.96, 0.014, 0.0), edge_material)

	var title := Label3D.new()
	title.text = "GORILLA MOVEMENT LAB\nBASEPLATE TEST"
	title.position = Vector3(0.0, 2.5, -5.0)
	title.font_size = 64
	title.pixel_size = 0.006
	title.modulate = Color(0.86, 1.0, 0.94)
	title.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	title.vertical_alignment = VERTICAL_ALIGNMENT_CENTER
	title.billboard = BaseMaterial3D.BILLBOARD_ENABLED
	add_child(title)

	var instructions := Label3D.new()
	instructions.text = "PUT YOUR HANDS ON THE FLOOR\nPUSH BACK TO MOVE  •  RELEASE TO COAST"
	instructions.position = Vector3(0.0, 1.65, -5.0)
	instructions.font_size = 28
	instructions.pixel_size = 0.006
	instructions.modulate = Color(1.0, 0.72, 0.55)
	instructions.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	instructions.vertical_alignment = VERTICAL_ALIGNMENT_CENTER
	instructions.billboard = BaseMaterial3D.BILLBOARD_ENABLED
	add_child(instructions)


func _add_box(size: Vector3, at: Vector3, material: Material) -> void:
	var mesh := BoxMesh.new()
	mesh.size = size
	var instance := MeshInstance3D.new()
	instance.mesh = mesh
	instance.material_override = material
	instance.position = at
	add_child(instance)


func _material(color: Color, roughness: float) -> StandardMaterial3D:
	var material := StandardMaterial3D.new()
	material.albedo_color = color
	material.roughness = roughness
	return material


func _make_hand_visual(hand: XRController3D, color: Color) -> void:
	var ball := SphereMesh.new()
	ball.radius = 0.095
	ball.height = 0.19
	var visual := MeshInstance3D.new()
	visual.name = "HandMarker"
	visual.mesh = ball
	visual.material_override = _material(color, 0.48)
	hand.add_child(visual)


func _make_arm(color: Color) -> MeshInstance3D:
	var cylinder := CylinderMesh.new()
	cylinder.top_radius = 0.055
	cylinder.bottom_radius = 0.075
	cylinder.height = 1.0
	var arm := MeshInstance3D.new()
	arm.name = "ArmVisual"
	arm.mesh = cylinder
	arm.material_override = _material(color, 0.72)
	add_child(arm)
	return arm


func _update_arm(arm: MeshInstance3D, hand: XRController3D, side: float) -> void:
	if not hand.get_is_active():
		arm.visible = false
		return

	var shoulder: Vector3 = head.global_position + head.global_basis * Vector3(0.22 * side, -0.27, -0.05)
	var hand_position: Vector3 = hand.global_position
	var direction: Vector3 = hand_position - shoulder
	var length: float = direction.length()
	if length < 0.02:
		arm.visible = false
		return

	arm.visible = true
	var rotation_basis := Basis(Quaternion(Vector3.UP, direction.normalized()))
	var scaled_basis := rotation_basis.scaled(Vector3(1.0, length, 1.0))
	arm.global_transform = Transform3D(scaled_basis, shoulder + direction * 0.5)
