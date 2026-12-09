trace window: 5374 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      44.3     0.55     1.20
AndroidOwner:measureAndLayout                           168      21.5     0.13     0.35
traversal                                                81      16.6     0.20     0.68
draw-VRI[MainActivity]                                   81      16.0     0.20     0.67
animation                                                75      15.8     0.21     0.40
compose:lazy:prefetch:compose                            46      14.1     0.31     0.48
Compose:recompose                                        46      11.8     0.26     0.41
Record View#draw()                                       81      11.7     0.14     0.62
input                                                    81      11.5     0.14     0.24
VRI[MainActivity]                                        81      11.3     0.14     0.24
compose:lazy:prefetch:execute:urgent                     17      10.8     0.63     0.81
compose:lazy:prefetch:measure                            46       9.7     0.21     0.35
AndroidOwner:draw                                        81       9.3     0.11     0.61
TextStringSimpleNode::measure                           107       8.6     0.08     0.26
AndroidOwner:onTouch                                     96       6.5     0.07     0.46
postAndWait                                              81       3.7     0.05     0.08
compose:lazy:prefetch:apply                              46       3.7     0.08     0.14
TextLayout:initLayout                                   104       3.6     0.03     0.09
PausedComposition:applyChanges                           46       3.5     0.08     0.13
AndroidOwner:outOfFrameExecutor                          45       3.1     0.07     0.13
Constructing StaticLayout                               104       3.0     0.03     0.07
Compose:deactivate                                       46       2.9     0.06     0.12
Compose:onForgotten                                      65       1.3     0.02     0.10
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.02
Compose:recordChanges                                    46       0.9     0.02     0.04
deliverInputEvent src=0x# eventTimeNano=# id=0xe79ce      1       0.8     0.77     0.77
ViewPostImeInputStage id=0xe79ce1d1                       1       0.6     0.61     0.61
Compose:onPositionedCallbacks                           122       0.5     0.00     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xc#         3       0.4     0.15     0.18
ViewPostImeInputStage id=0xc#                             3       0.4     0.13     0.16
Compose:onRemembered                                     46       0.4     0.01     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xef#ec      1       0.4     0.37     0.37
ViewPostImeInputStage id=0xef#ec                          1       0.3     0.33     0.33
Choreographer#onVsync                                    81       0.3     0.00     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xd#         2       0.2     0.11     0.11
deliverInputEvent src=0x# eventTimeNano=# id=0xf4aed      1       0.2     0.19     0.19
ViewPostImeInputStage id=0xd#                             2       0.2     0.09     0.09
deliverInputEvent src=0x# eventTimeNano=# id=0xe06b#      1       0.2     0.18     0.18
deliverInputEvent src=0x# eventTimeNano=# id=0xcf7a8      1       0.2     0.17     0.17
deliverInputEvent src=0x# eventTimeNano=# id=0xf#c24      1       0.2     0.17     0.17

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     466.9     5.76    10.93
Drawing  0.00  0.00 #.00 #.00                            81     460.3     5.68    10.86
eglSwapBuffersWithDamageKHR                              81     423.0     5.22     6.23
egl::Surface::swapWithDamage                             81     422.5     5.22     6.22
WindowSurfaceVk::swapImpl                                81     422.2     5.21     6.22
WindowSurfaceVk::present                                 81     422.0     5.21     6.22
QueuePresentKHR                                          81     417.5     5.15     6.15
flush commands                                           81      20.0     0.25     0.35
~GraphicBuffer                                           81      14.7     0.18     0.28
freeBuffer                                               81      14.7     0.18     0.28
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      10.8     0.07     0.12
queueBuffer                                             162       9.4     0.06     0.18
reportMetricsWithPresentTime                             81       5.4     0.07     4.64
ContextVk::flushAndSubmitCommands                       162       4.8     0.03     0.10
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       3.8     0.02     0.08
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.5     0.04     0.07
Renderer::flushRenderPassCommands                       162       3.4     0.02     0.06
RenderPassCommandBufferHelper::flushToPrimary           162       3.2     0.02     0.06
FillRectOp                                              786       3.1     0.00     0.04
SecondaryCommandBuffer::executeCommands                 245       2.8     0.01     0.06
AtlasTextOp                                             484       2.7     0.01     0.03
CircularRRectOp                                        1052       2.6     0.00     0.03
PathStencilCoverOp                                      162       2.5     0.02     0.05
syncFrameState                                           81       2.3     0.03     0.06
prepareTree                                              81       2.0     0.03     0.05
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.01
importBuffer                                             81       1.2     0.02     0.02
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.00     0.01
Renderer::flushOutsideRPCommands                         83       1.1     0.01     0.03
query                                                  1863       1.0     0.00     0.01
Acquire Swap Image Before Swap                           81       1.0     0.01     0.11
AcquireNextImageKHR                                      81       1.0     0.01     0.11
CommandQueue::submitCommands                            162       0.8     0.00     0.01
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.7     0.01     0.10
CircleOp                                                146       0.7     0.00     0.02
DrawAtlasPathOp                                         162       0.6     0.00     0.02
egl::Surface::prepareSwap                               162       0.6     0.00     0.01
CommandQueue::queueSubmit                               162       0.5     0.00     0.01
CALLBACK_ANIMATION                                       63       0.5     0.01     0.01
unlock                                                   81       0.4     0.01     0.01
